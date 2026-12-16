/*
 * Copyright 2026 The drmaa-slurm-java authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#define _POSIX_C_SOURCE 200809L

#include <ctype.h>
#include <jni.h>
#include <limits.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "drmaa_api.h"
#include "drmaa_loader.h"

#define ERROR_BUFFER_SIZE         (DRMAA_ERROR_STRING_BUFFER + 1)
#define JOB_ID_BUFFER_SIZE        4096
#define ATTR_NAME_BUFFER_SIZE     (DRMAA_ATTR_BUFFER + 1)
#define ATTR_VALUE_SCAN_BUFFER    16384
#define ATTR_VALUE_FULL_BUFFER    65536
#define INFO_BUFFER_SIZE          4096
#define SIGNAL_BUFFER_SIZE        (DRMAA_SIGNAL_BUFFER + 1)

/* JobInfoImpl status layout; keep in sync with JobInfoImpl.java. */
#define STATUS_EXITED    0x00000001
#define STATUS_SIGNALED  0x00000002
#define STATUS_COREDUMP  0x00000004
#define STATUS_ABORTED   0x00000008
#define STATUS_EXIT_SHIFT 4
#define STATUS_EXIT_MASK  0xFF

/* ------------------------------------------------------------------ */
/* Global state                                                        */
/* ------------------------------------------------------------------ */

static pthread_mutex_t g_load_lock = PTHREAD_MUTEX_INITIALIZER;
static drmaa_api_t g_drmaa;
static int g_load_state = 0; /* 0 = not loaded, 1 = loaded, -1 = failed */
static char g_load_error[8192];
/*
 * slurm-drmaa versions up to 1.1.6 handle drmaa_block_email backwards:
 * "0" frees mail_user and "1" leaves it.  It still leaves mail_type set,
 * and Slurm fills a missing MailUser with the submitting user name, so
 * mail can still be sent.  When the loaded backend identifies itself as
 * slurm-drmaa, nativeSetAttributeValue flips drmaa_block_email on the wire
 * and JobTemplateImpl withholds the drmaa_v_email vector while e-mail is
 * blocked.  Can be overridden with -Ddrmaa.block_email.workaround=true|false.
 */
static int g_invert_block_email = 0;

static pthread_mutex_t g_template_lock = PTHREAD_MUTEX_INITIALIZER;
static drmaa_job_template_t **g_templates = NULL;
static size_t g_template_capacity = 0;

typedef struct {
    char **items;
    size_t count;
    size_t capacity;
} string_list_t;

/* ------------------------------------------------------------------ */
/* Small utilities                                                     */
/* ------------------------------------------------------------------ */

static void clear_error(char *error, size_t error_len) {
    if (error != NULL && error_len > 0) {
        error[0] = '\0';
    }
}

static char *copy_c_string(const char *value) {
    size_t length;
    char *copy;

    if (value == NULL) {
        return NULL;
    }
    length = strlen(value);
    copy = (char *) malloc(length + 1);
    if (copy != NULL) {
        memcpy(copy, value, length + 1);
    }
    return copy;
}

static int contains_case_insensitive(const char *haystack, const char *needle) {
    size_t needle_len;
    const char *p;
    size_t i;

    if (haystack == NULL || needle == NULL || needle[0] == '\0') {
        return 0;
    }
    needle_len = strlen(needle);
    for (p = haystack; *p != '\0'; p++) {
        for (i = 0; i < needle_len; i++) {
            if (p[i] == '\0'
                    || tolower((unsigned char) p[i])
                        != tolower((unsigned char) needle[i])) {
                break;
            }
        }
        if (i == needle_len) {
            return 1;
        }
    }
    return 0;
}

static void throw_named(JNIEnv *env, const char *class_name, const char *message) {
    jclass cls;

    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    cls = (*env)->FindClass(env, class_name);
    if (cls == NULL) {
        (*env)->ExceptionClear(env);
        cls = (*env)->FindClass(env, "java/lang/RuntimeException");
        if (cls == NULL) {
            (*env)->ExceptionClear(env);
            return;
        }
    }
    (*env)->ThrowNew(env, cls, message != NULL ? message : "");
    (*env)->DeleteLocalRef(env, cls);
}

static void throw_out_of_memory(JNIEnv *env, const char *detail) {
    throw_named(env, "java/lang/OutOfMemoryError",
                detail != NULL ? detail : "Out of memory in the DRMAA JNI bridge");
}

static const char *exception_class_for_code(int code) {
    switch (code) {
        case DRMAA_ERRNO_INTERNAL_ERROR:
            return "org/ggf/drmaa/InternalException";
        case DRMAA_ERRNO_DRM_COMMUNICATION_FAILURE:
            return "org/ggf/drmaa/DrmCommunicationException";
        case DRMAA_ERRNO_AUTH_FAILURE:
            return "org/ggf/drmaa/AuthorizationException";
        case DRMAA_ERRNO_INVALID_ARGUMENT:
            return "java/lang/IllegalArgumentException";
        case DRMAA_ERRNO_NO_ACTIVE_SESSION:
            return "org/ggf/drmaa/NoActiveSessionException";
        case DRMAA_ERRNO_NO_MEMORY:
            return "java/lang/OutOfMemoryError";
        case DRMAA_ERRNO_INVALID_CONTACT_STRING:
            return "org/ggf/drmaa/InvalidContactStringException";
        case DRMAA_ERRNO_DEFAULT_CONTACT_STRING_ERROR:
            return "org/ggf/drmaa/DefaultContactStringException";
        case DRMAA_ERRNO_NO_DEFAULT_CONTACT_STRING_SELECTED:
            return "org/ggf/drmaa/NoDefaultContactStringException";
        case DRMAA_ERRNO_DRMS_INIT_FAILED:
            return "org/ggf/drmaa/DrmsInitException";
        case DRMAA_ERRNO_ALREADY_ACTIVE_SESSION:
            return "org/ggf/drmaa/AlreadyActiveSessionException";
        case DRMAA_ERRNO_DRMS_EXIT_ERROR:
            return "org/ggf/drmaa/DrmsExitException";
        case DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT:
            return "org/ggf/drmaa/InvalidAttributeFormatException";
        case DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE:
            return "org/ggf/drmaa/InvalidAttributeValueException";
        case DRMAA_ERRNO_CONFLICTING_ATTRIBUTE_VALUES:
            return "org/ggf/drmaa/ConflictingAttributeValuesException";
        case DRMAA_ERRNO_TRY_LATER:
            return "org/ggf/drmaa/TryLaterException";
        case DRMAA_ERRNO_DENIED_BY_DRM:
            return "org/ggf/drmaa/DeniedByDrmException";
        case DRMAA_ERRNO_INVALID_JOB:
            return "org/ggf/drmaa/InvalidJobException";
        case DRMAA_ERRNO_RESUME_INCONSISTENT_STATE:
            return "org/ggf/drmaa/ResumeInconsistentStateException";
        case DRMAA_ERRNO_SUSPEND_INCONSISTENT_STATE:
            return "org/ggf/drmaa/SuspendInconsistentStateException";
        case DRMAA_ERRNO_HOLD_INCONSISTENT_STATE:
            return "org/ggf/drmaa/HoldInconsistentStateException";
        case DRMAA_ERRNO_RELEASE_INCONSISTENT_STATE:
            return "org/ggf/drmaa/ReleaseInconsistentStateException";
        case DRMAA_ERRNO_EXIT_TIMEOUT:
            return "org/ggf/drmaa/ExitTimeoutException";
        case DRMAA_ERRNO_NO_RUSAGE:
        case DRMAA_ERRNO_NO_MORE_ELEMENTS:
        default:
            return "org/ggf/drmaa/InternalException";
    }
}

static void throw_drmaa(JNIEnv *env, int code, const char *detail,
                        const char *fallback) {
    char message[ERROR_BUFFER_SIZE + 256];
    const char *text = detail;

    if (text == NULL || text[0] == '\0') {
        text = fallback;
    }
    if ((text == NULL || text[0] == '\0') && g_drmaa.strerror_fn != NULL) {
        const char *system_text = g_drmaa.strerror_fn(code);
        if (system_text != NULL && system_text[0] != '\0') {
            text = system_text;
        }
    }
    if (text == NULL || text[0] == '\0') {
        text = "DRMAA operation failed";
    }
    snprintf(message, sizeof(message), "%s", text);
    message[sizeof(message) - 1] = '\0';
    throw_named(env, exception_class_for_code(code), message);
}

static void throw_unsupported(JNIEnv *env, const char *name) {
    char message[512];
    snprintf(message, sizeof(message),
             "Attribute is not supported by the DRMAA C library: %s",
             name != NULL ? name : "(null)");
    message[sizeof(message) - 1] = '\0';
    throw_named(env, "org/ggf/drmaa/UnsupportedAttributeException", message);
}

static void throw_invalid_template(JNIEnv *env) {
    throw_named(env, "org/ggf/drmaa/InvalidJobTemplateException",
                "Job template is invalid or was already deleted");
}

static int is_iteration_end(int code) {
    /*
     * slurm-drmaa returns NO_MORE_ELEMENTS (25) from drmaa_get_next_*.
     * SGE returns INVALID_ATTRIBUTE_VALUE (14) when iteration is exhausted.
     */
    return code == DRMAA_ERRNO_NO_MORE_ELEMENTS
        || code == DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE;
}

/* ------------------------------------------------------------------ */
/* Java string helpers                                                 */
/* ------------------------------------------------------------------ */

static int acquire_utf(JNIEnv *env, jstring value, const char **out) {
    *out = NULL;
    if (value == NULL) {
        return 1;
    }
    *out = (*env)->GetStringUTFChars(env, value, NULL);
    return *out != NULL;
}

static void release_utf(JNIEnv *env, jstring value, const char *chars) {
    if (value != NULL && chars != NULL) {
        (*env)->ReleaseStringUTFChars(env, value, chars);
    }
}

/* Reads a Java system property.  Returns 1 if the property is non-empty. */
static int read_system_property(JNIEnv *env, const char *key,
                                char *out, size_t out_len) {
    jclass system_class;
    jmethodID get_property;
    jstring jkey;
    jstring jvalue;
    const char *chars;

    if (out == NULL || out_len == 0) {
        return 0;
    }
    out[0] = '\0';

    system_class = (*env)->FindClass(env, "java/lang/System");
    if (system_class == NULL) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    get_property = (*env)->GetStaticMethodID(
            env, system_class, "getProperty",
            "(Ljava/lang/String;)Ljava/lang/String;");
    if (get_property == NULL) {
        (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, system_class);
        return 0;
    }

    jkey = (*env)->NewStringUTF(env, key);
    if (jkey == NULL) {
        (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, system_class);
        return 0;
    }
    jvalue = (jstring) (*env)->CallStaticObjectMethod(
            env, system_class, get_property, jkey);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        jvalue = NULL;
    } else if (jvalue != NULL) {
        chars = (*env)->GetStringUTFChars(env, jvalue, NULL);
        if (chars == NULL) {
            (*env)->ExceptionClear(env);
        } else {
            if (chars[0] != '\0') {
                snprintf(out, out_len, "%s", chars);
                out[out_len - 1] = '\0';
            }
            (*env)->ReleaseStringUTFChars(env, jvalue, chars);
        }
    }

    if (jvalue != NULL) {
        (*env)->DeleteLocalRef(env, jvalue);
    }
    (*env)->DeleteLocalRef(env, jkey);
    (*env)->DeleteLocalRef(env, system_class);
    return out[0] != '\0';
}

/* ------------------------------------------------------------------ */
/* Library loading                                                     */
/* ------------------------------------------------------------------ */

static int ensure_api(JNIEnv *env) {
    int state;

    pthread_mutex_lock(&g_load_lock);
    if (g_load_state == 0) {
        char configured[4096];
        const char *explicit_path = NULL;

        memset(&g_drmaa, 0, sizeof(g_drmaa));
        g_load_error[0] = '\0';
        if (read_system_property(env, "drmaa.library", configured, sizeof(configured))) {
            explicit_path = configured;
        } else {
            const char *environment_path = getenv("DRMAA_LIBRARY_PATH");
            if (environment_path != NULL && environment_path[0] != '\0') {
                explicit_path = environment_path;
            }
        }
        if (drmaa_load_library(explicit_path, &g_drmaa, g_load_error, sizeof(g_load_error)) == 0) {
            char impl[INFO_BUFFER_SIZE];
            char impl_error[ERROR_BUFFER_SIZE];
            char workaround[64];
            int invert = 0;

            impl[0] = '\0';
            impl_error[0] = '\0';
            if (g_drmaa.get_DRMAA_implementation != NULL
                    && g_drmaa.get_DRMAA_implementation(
                            impl, sizeof(impl) - 1,
                            impl_error, sizeof(impl_error) - 1) == DRMAA_ERRNO_SUCCESS) {
                impl[sizeof(impl) - 1] = '\0';
                if (contains_case_insensitive(impl, "drmaa for slurm")
                        || contains_case_insensitive(impl, "slurm-drmaa")) {
                    invert = 1;
                }
            }
            if (read_system_property(env, "drmaa.block_email.workaround",
                                     workaround, sizeof(workaround))) {
                if (strcmp(workaround, "false") == 0 || strcmp(workaround, "0") == 0
                        || strcmp(workaround, "no") == 0 || strcmp(workaround, "off") == 0) {
                    invert = 0;
                } else if (strcmp(workaround, "true") == 0 || strcmp(workaround, "1") == 0
                        || strcmp(workaround, "yes") == 0 || strcmp(workaround, "on") == 0) {
                    invert = 1;
                }
            }
            g_invert_block_email = invert;
            g_load_state = 1;
        } else {
            g_load_error[sizeof(g_load_error) - 1] = '\0';
            g_load_state = -1;
        }
    }
    state = g_load_state;
    pthread_mutex_unlock(&g_load_lock);

    if (state == 1) {
        return 1;
    }
    throw_named(env, "java/lang/UnsatisfiedLinkError", g_load_error);
    return 0;
}

/* ------------------------------------------------------------------ */
/* Template table                                                      */
/* ------------------------------------------------------------------ */

static int template_table_insert(drmaa_job_template_t *jt) {
    size_t index = (size_t) -1;
    size_t i;

    pthread_mutex_lock(&g_template_lock);
    for (i = 0; i < g_template_capacity; i++) {
        if (g_templates[i] == NULL) {
            index = i;
            break;
        }
    }
    if (index == (size_t) -1) {
        size_t new_capacity = (g_template_capacity == 0) ? 32 : g_template_capacity * 2;
        drmaa_job_template_t **new_table;

        if (new_capacity > (size_t) INT_MAX) {
            pthread_mutex_unlock(&g_template_lock);
            return -1;
        }
        new_table = (drmaa_job_template_t **) realloc(
                g_templates, new_capacity * sizeof(drmaa_job_template_t *));
        if (new_table == NULL) {
            pthread_mutex_unlock(&g_template_lock);
            return -1;
        }
        memset(new_table + g_template_capacity, 0,
               (new_capacity - g_template_capacity) * sizeof(drmaa_job_template_t *));
        index = g_template_capacity;
        g_templates = new_table;
        g_template_capacity = new_capacity;
    }
    g_templates[index] = jt;
    pthread_mutex_unlock(&g_template_lock);
    return (int) index;
}

static drmaa_job_template_t *template_table_get(int id) {
    drmaa_job_template_t *jt = NULL;

    if (id < 0) {
        return NULL;
    }
    pthread_mutex_lock(&g_template_lock);
    if ((size_t) id < g_template_capacity) {
        jt = g_templates[id];
    }
    pthread_mutex_unlock(&g_template_lock);
    return jt;
}

static drmaa_job_template_t *template_table_take(int id) {
    drmaa_job_template_t *jt = NULL;

    if (id < 0) {
        return NULL;
    }
    pthread_mutex_lock(&g_template_lock);
    if ((size_t) id < g_template_capacity) {
        jt = g_templates[id];
        g_templates[id] = NULL;
    }
    pthread_mutex_unlock(&g_template_lock);
    return jt;
}

static drmaa_job_template_t *template_table_take_any(void) {
    drmaa_job_template_t *jt = NULL;
    size_t i;

    pthread_mutex_lock(&g_template_lock);
    for (i = 0; i < g_template_capacity; i++) {
        if (g_templates[i] != NULL) {
            jt = g_templates[i];
            g_templates[i] = NULL;
            break;
        }
    }
    pthread_mutex_unlock(&g_template_lock);
    return jt;
}

static drmaa_job_template_t *require_template(JNIEnv *env, int id) {
    drmaa_job_template_t *jt = template_table_get(id);
    if (jt == NULL) {
        throw_invalid_template(env);
    }
    return jt;
}

/* ------------------------------------------------------------------ */
/* String lists                                                        */
/* ------------------------------------------------------------------ */

static void string_list_init(string_list_t *list) {
    list->items = NULL;
    list->count = 0;
    list->capacity = 0;
}

static void string_list_free(string_list_t *list) {
    size_t i;
    for (i = 0; i < list->count; i++) {
        free(list->items[i]);
    }
    free(list->items);
    string_list_init(list);
}

static int string_list_add(string_list_t *list, const char *value) {
    char *copy;

    if (list->count == list->capacity) {
        size_t new_capacity = (list->capacity == 0) ? 16 : list->capacity * 2;
        char **new_items;

        if (new_capacity < list->capacity
                || new_capacity > (size_t) INT_MAX / sizeof(char *)) {
            return -1;
        }
        new_items = (char **) realloc(list->items, new_capacity * sizeof(char *));
        if (new_items == NULL) {
            return -1;
        }
        list->items = new_items;
        list->capacity = new_capacity;
    }
    copy = copy_c_string(value != NULL ? value : "");
    if (copy == NULL) {
        return -1;
    }
    list->items[list->count++] = copy;
    return 0;
}

/*
 * Iterates a DRMAA name iterator into out.  The caller owns the C iterator
 * and must release it.  Returns DRMAA_ERRNO_SUCCESS or an error code.
 */
static int collect_attr_names(drmaa_attr_names_t *names, string_list_t *out,
                              char *error, size_t error_len) {
    char buffer[ATTR_NAME_BUFFER_SIZE];
    int rc;

    if (names == NULL) {
        return DRMAA_ERRNO_SUCCESS;
    }
    for (;;) {
        buffer[0] = '\0';
        buffer[sizeof(buffer) - 1] = '\0';
        rc = g_drmaa.get_next_attr_name(names, buffer, sizeof(buffer) - 1);
        if (rc == DRMAA_ERRNO_SUCCESS) {
            buffer[sizeof(buffer) - 1] = '\0';
            if (string_list_add(out, buffer) != 0) {
                clear_error(error, error_len);
                snprintf(error, error_len, "Out of memory while reading attribute names");
                return DRMAA_ERRNO_NO_MEMORY;
            }
        } else if (is_iteration_end(rc)) {
            return DRMAA_ERRNO_SUCCESS;
        } else {
            return rc;
        }
    }
}

static int collect_attr_values(drmaa_attr_values_t *values, string_list_t *out,
                               char *error, size_t error_len) {
    char buffer[ATTR_VALUE_SCAN_BUFFER];
    int rc;

    if (values == NULL) {
        return DRMAA_ERRNO_SUCCESS;
    }
    for (;;) {
        buffer[0] = '\0';
        buffer[sizeof(buffer) - 1] = '\0';
        rc = g_drmaa.get_next_attr_value(values, buffer, sizeof(buffer) - 1);
        if (rc == DRMAA_ERRNO_SUCCESS) {
            buffer[sizeof(buffer) - 1] = '\0';
            if (string_list_add(out, buffer) != 0) {
                clear_error(error, error_len);
                snprintf(error, error_len, "Out of memory while reading attribute values");
                return DRMAA_ERRNO_NO_MEMORY;
            }
        } else if (is_iteration_end(rc)) {
            return DRMAA_ERRNO_SUCCESS;
        } else {
            return rc;
        }
    }
}

static int collect_job_ids(drmaa_job_ids_t *ids, string_list_t *out,
                           char *error, size_t error_len) {
    char buffer[JOB_ID_BUFFER_SIZE];
    int rc;

    if (ids == NULL) {
        return DRMAA_ERRNO_SUCCESS;
    }
    for (;;) {
        buffer[0] = '\0';
        buffer[sizeof(buffer) - 1] = '\0';
        rc = g_drmaa.get_next_job_id(ids, buffer, sizeof(buffer) - 1);
        if (rc == DRMAA_ERRNO_SUCCESS) {
            buffer[sizeof(buffer) - 1] = '\0';
            if (string_list_add(out, buffer) != 0) {
                clear_error(error, error_len);
                snprintf(error, error_len, "Out of memory while reading job ids");
                return DRMAA_ERRNO_NO_MEMORY;
            }
        } else if (is_iteration_end(rc)) {
            return DRMAA_ERRNO_SUCCESS;
        } else {
            return rc;
        }
    }
}

static jobjectArray to_string_array(JNIEnv *env, const string_list_t *list) {
    jclass string_class;
    jobjectArray array;
    size_t i;

    string_class = (*env)->FindClass(env, "java/lang/String");
    if (string_class == NULL) {
        return NULL;
    }
    if (list->count > (size_t) INT_MAX) {
        (*env)->DeleteLocalRef(env, string_class);
        throw_out_of_memory(env, "Too many elements for a Java array");
        return NULL;
    }
    array = (*env)->NewObjectArray(env, (jsize) list->count, string_class, NULL);
    (*env)->DeleteLocalRef(env, string_class);
    if (array == NULL) {
        return NULL;
    }
    for (i = 0; i < list->count; i++) {
        jstring element = (*env)->NewStringUTF(env, list->items[i]);
        if (element == NULL) {
            (*env)->DeleteLocalRef(env, array);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, array, (jsize) i, element);
        (*env)->DeleteLocalRef(env, element);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, array);
            return NULL;
        }
    }
    return array;
}

/* ------------------------------------------------------------------ */
/* Attribute support checks                                            */
/* ------------------------------------------------------------------ */

/*
 * Checks whether name is listed by drmaa_get_attribute_names (vector == 0)
 * or drmaa_get_vector_attribute_names (vector != 0).  Returns 1 when the
 * check was completed, 0 when an exception was thrown.
 */
static int attribute_is_supported(JNIEnv *env, const char *name, int vector,
                                  int *supported) {
    drmaa_attr_names_t *names = NULL;
    char error[ERROR_BUFFER_SIZE];
    char buffer[ATTR_NAME_BUFFER_SIZE];
    int rc;
    int result = 0;

    *supported = 0;
    clear_error(error, sizeof(error) - 1);

    if (vector) {
        rc = g_drmaa.get_vector_attribute_names(&names, error, sizeof(error) - 1);
    } else {
        rc = g_drmaa.get_attribute_names(&names, error, sizeof(error) - 1);
    }
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "Could not read supported attribute names");
        return 0;
    }
    if (names == NULL) {
        return 1;
    }

    for (;;) {
        buffer[0] = '\0';
        buffer[sizeof(buffer) - 1] = '\0';
        rc = g_drmaa.get_next_attr_name(names, buffer, sizeof(buffer) - 1);
        if (rc == DRMAA_ERRNO_SUCCESS) {
            buffer[sizeof(buffer) - 1] = '\0';
            if (strcmp(buffer, name) == 0) {
                *supported = 1;
                result = 1;
                break;
            }
        } else if (is_iteration_end(rc)) {
            result = 1;
            break;
        } else {
            clear_error(error, sizeof(error) - 1);
            snprintf(error, sizeof(error) - 1, "Could not read supported attribute names");
            throw_drmaa(env, rc, error, "Could not read supported attribute names");
            result = 0;
            break;
        }
    }
    g_drmaa.release_attr_names(names);
    return result;
}

/* ------------------------------------------------------------------ */
/* Session lifecycle and information                                   */
/* ------------------------------------------------------------------ */

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeInit
  (JNIEnv *env, jobject self, jstring contact) {
    const char *contact_utf = NULL;
    char error[ERROR_BUFFER_SIZE];
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return;
    }
    if (!acquire_utf(env, contact, &contact_utf)) {
        return;
    }
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.init(contact_utf, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    release_utf(env, contact, contact_utf);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_init failed");
    }
}

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeExit
  (JNIEnv *env, jobject self) {
    char error[ERROR_BUFFER_SIZE];
    char delete_error[ERROR_BUFFER_SIZE];
    char exit_error[ERROR_BUFFER_SIZE];
    int first_delete_rc = DRMAA_ERRNO_SUCCESS;
    drmaa_job_template_t *jt;
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return;
    }

    clear_error(delete_error, sizeof(delete_error));
    clear_error(exit_error, sizeof(exit_error));

    /* Delete all templates that are still alive in this JNI session. */
    while ((jt = template_table_take_any()) != NULL) {
        int delete_rc;
        clear_error(error, sizeof(error) - 1);
        delete_rc = g_drmaa.delete_job_template(jt, error, sizeof(error) - 1);
        error[sizeof(error) - 1] = '\0';
        if (delete_rc != DRMAA_ERRNO_SUCCESS && first_delete_rc == DRMAA_ERRNO_SUCCESS) {
            first_delete_rc = delete_rc;
            snprintf(delete_error, sizeof(delete_error), "%s", error);
            delete_error[sizeof(delete_error) - 1] = '\0';
        }
    }

    rc = g_drmaa.exit_fn(exit_error, sizeof(exit_error) - 1);
    exit_error[sizeof(exit_error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, exit_error, "drmaa_exit failed");
    } else if (first_delete_rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, first_delete_rc, delete_error,
                    "drmaa_delete_job_template failed during exit");
    }
}

static jstring drmaa_info_string(JNIEnv *env, int kind) {
    char buffer[INFO_BUFFER_SIZE];
    char error[ERROR_BUFFER_SIZE];
    int rc;

    if (!ensure_api(env)) {
        return NULL;
    }
    buffer[0] = '\0';
    buffer[sizeof(buffer) - 1] = '\0';
    clear_error(error, sizeof(error) - 1);

    if (kind == 0) {
        rc = g_drmaa.get_contact(buffer, sizeof(buffer) - 1, error, sizeof(error) - 1);
    } else if (kind == 1) {
        rc = g_drmaa.get_DRM_system(buffer, sizeof(buffer) - 1, error, sizeof(error) - 1);
    } else {
        rc = g_drmaa.get_DRMAA_implementation(buffer, sizeof(buffer) - 1, error, sizeof(error) - 1);
    }
    error[sizeof(error) - 1] = '\0';
    buffer[sizeof(buffer) - 1] = '\0';

    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "Could not query DRMAA session information");
        return NULL;
    }
    return (*env)->NewStringUTF(env, buffer);
}

JNIEXPORT jstring JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeGetContact
  (JNIEnv *env, jobject self) {
    (void) self;
    return drmaa_info_string(env, 0);
}

JNIEXPORT jstring JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeGetDRMSInfo
  (JNIEnv *env, jobject self) {
    (void) self;
    return drmaa_info_string(env, 1);
}

JNIEXPORT jstring JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeGetDRMAAImplementation
  (JNIEnv *env, jobject self) {
    (void) self;
    return drmaa_info_string(env, 2);
}

JNIEXPORT jboolean JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeBlockEmailWorkaroundActive
  (JNIEnv *env, jobject self) {
    (void) self;
    if (!ensure_api(env)) {
        return JNI_FALSE;
    }
    return g_invert_block_email ? JNI_TRUE : JNI_FALSE;
}

/* ------------------------------------------------------------------ */
/* Job templates                                                       */
/* ------------------------------------------------------------------ */

JNIEXPORT jint JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeAllocateJobTemplate
  (JNIEnv *env, jobject self) {
    drmaa_job_template_t *jt = NULL;
    char error[ERROR_BUFFER_SIZE];
    int rc;
    int id;

    (void) self;
    if (!ensure_api(env)) {
        return -1;
    }
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.allocate_job_template(&jt, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_allocate_job_template failed");
        return -1;
    }
    if (jt == NULL) {
        throw_named(env, "org/ggf/drmaa/InternalException",
                    "drmaa_allocate_job_template returned a null template");
        return -1;
    }
    id = template_table_insert(jt);
    if (id < 0) {
        char delete_error[ERROR_BUFFER_SIZE];
        clear_error(delete_error, sizeof(delete_error));
        (void) g_drmaa.delete_job_template(jt, delete_error, sizeof(delete_error) - 1);
        throw_out_of_memory(env, "Could not store the job template");
        return -1;
    }
    return (jint) id;
}

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeDeleteJobTemplate
  (JNIEnv *env, jobject self, jint jt_id) {
    drmaa_job_template_t *jt;
    char error[ERROR_BUFFER_SIZE];
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return;
    }
    jt = template_table_take((int) jt_id);
    if (jt == NULL) {
        throw_invalid_template(env);
        return;
    }
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.delete_job_template(jt, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_delete_job_template failed");
    }
}

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeSetAttributeValue
  (JNIEnv *env, jobject self, jint jt_id, jstring name, jstring value) {
    drmaa_job_template_t *jt;
    const char *name_utf = NULL;
    const char *value_utf = NULL;
    char error[ERROR_BUFFER_SIZE];
    int supported = 0;
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return;
    }
    jt = require_template(env, (int) jt_id);
    if (jt == NULL) {
        return;
    }
    if (!acquire_utf(env, name, &name_utf)) {
        return;
    }
    if (name_utf == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Attribute name is null");
        return;
    }
    if (!attribute_is_supported(env, name_utf, 0, &supported)) {
        release_utf(env, name, name_utf);
        return;
    }
    if (!supported) {
        throw_unsupported(env, name_utf);
        release_utf(env, name, name_utf);
        return;
    }
    if (!acquire_utf(env, value, &value_utf)) {
        release_utf(env, name, name_utf);
        return;
    }

    {
        const char *wire_value = value_utf;
        if (g_invert_block_email && wire_value != NULL
                && strcmp(name_utf, "drmaa_block_email") == 0) {
            if (strcmp(wire_value, "1") == 0) {
                wire_value = "0";
            } else if (strcmp(wire_value, "0") == 0) {
                wire_value = "1";
            }
        }
        clear_error(error, sizeof(error) - 1);
        rc = g_drmaa.set_attribute(jt, name_utf, wire_value, error, sizeof(error) - 1);
    }
    error[sizeof(error) - 1] = '\0';
    release_utf(env, value, value_utf);
    release_utf(env, name, name_utf);

    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_set_attribute failed for the attribute");
    }
}

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeSetAttributeValues
  (JNIEnv *env, jobject self, jint jt_id, jstring name, jobjectArray values) {
    drmaa_job_template_t *jt;
    const char *name_utf = NULL;
    const char **c_values = NULL;
    jstring *elements = NULL;
    jsize length = 0;
    jsize i;
    int supported = 0;
    int failed = 0;
    int rc = DRMAA_ERRNO_SUCCESS;
    char error[ERROR_BUFFER_SIZE];

    (void) self;
    if (!ensure_api(env)) {
        return;
    }
    jt = require_template(env, (int) jt_id);
    if (jt == NULL) {
        return;
    }
    if (!acquire_utf(env, name, &name_utf)) {
        return;
    }
    if (name_utf == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Attribute name is null");
        return;
    }
    if (!attribute_is_supported(env, name_utf, 1, &supported)) {
        release_utf(env, name, name_utf);
        return;
    }
    if (!supported) {
        throw_unsupported(env, name_utf);
        release_utf(env, name, name_utf);
        return;
    }

    if (values != NULL) {
        length = (*env)->GetArrayLength(env, values);
        c_values = (const char **) calloc((size_t) length + 1, sizeof(char *));
        elements = (jstring *) calloc(length > 0 ? (size_t) length : 1, sizeof(jstring));
        if (c_values == NULL || elements == NULL) {
            free(c_values);
            free(elements);
            release_utf(env, name, name_utf);
            throw_out_of_memory(env, "Out of memory while reading a vector attribute");
            return;
        }
        for (i = 0; i < length; i++) {
            jstring element = (jstring) (*env)->GetObjectArrayElement(env, values, i);
            if (element == NULL) {
                throw_named(env, "java/lang/NullPointerException",
                            "Vector attribute contains a null element");
                failed = 1;
                break;
            }
            elements[i] = element;
            c_values[i] = (*env)->GetStringUTFChars(env, element, NULL);
            if (c_values[i] == NULL) {
                failed = 1;
                break;
            }
        }
    }

    if (!failed) {
        clear_error(error, sizeof(error) - 1);
        rc = g_drmaa.set_vector_attribute(jt, name_utf, c_values, error, sizeof(error) - 1);
        error[sizeof(error) - 1] = '\0';
    }

    if (c_values != NULL && elements != NULL) {
        for (i = 0; i < length; i++) {
            if (elements[i] != NULL && c_values[i] != NULL) {
                (*env)->ReleaseStringUTFChars(env, elements[i], c_values[i]);
            }
            if (elements[i] != NULL) {
                (*env)->DeleteLocalRef(env, elements[i]);
            }
        }
    }
    free(c_values);
    free(elements);
    release_utf(env, name, name_utf);

    if (!failed && rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_set_vector_attribute failed for the attribute");
    }
}

JNIEXPORT jstring JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeRunJob
  (JNIEnv *env, jobject self, jint jt_id) {
    drmaa_job_template_t *jt;
    char error[ERROR_BUFFER_SIZE];
    char job_id[JOB_ID_BUFFER_SIZE];
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return NULL;
    }
    jt = require_template(env, (int) jt_id);
    if (jt == NULL) {
        return NULL;
    }
    job_id[0] = '\0';
    job_id[sizeof(job_id) - 1] = '\0';
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.run_job(job_id, sizeof(job_id) - 1, jt, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    job_id[sizeof(job_id) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_run_job failed");
        return NULL;
    }
    return (*env)->NewStringUTF(env, job_id);
}

JNIEXPORT jobjectArray JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeRunBulkJobs
  (JNIEnv *env, jobject self, jint jt_id, jint start, jint end, jint incr) {
    drmaa_job_template_t *jt;
    drmaa_job_ids_t *ids = NULL;
    string_list_t list;
    char error[ERROR_BUFFER_SIZE];
    int rc;
    jobjectArray result;

    (void) self;
    if (!ensure_api(env)) {
        return NULL;
    }
    jt = require_template(env, (int) jt_id);
    if (jt == NULL) {
        return NULL;
    }
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.run_bulk_jobs(&ids, jt, (int) start, (int) end, (int) incr,
                               error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        if (ids != NULL) {
            g_drmaa.release_job_ids(ids);
        }
        throw_drmaa(env, rc, error, "drmaa_run_bulk_jobs failed");
        return NULL;
    }

    string_list_init(&list);
    rc = collect_job_ids(ids, &list, error, sizeof(error) - 1);
    if (ids != NULL) {
        g_drmaa.release_job_ids(ids);
    }
    if (rc != DRMAA_ERRNO_SUCCESS) {
        string_list_free(&list);
        throw_drmaa(env, rc, error, "Could not read the bulk job ids");
        return NULL;
    }
    result = to_string_array(env, &list);
    string_list_free(&list);
    return result;
}

JNIEXPORT jobjectArray JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeGetAttributeNames
  (JNIEnv *env, jobject self, jint jt_id) {
    drmaa_job_template_t *jt;
    drmaa_attr_names_t *names = NULL;
    string_list_t list;
    char error[ERROR_BUFFER_SIZE];
    int rc;
    jobjectArray result;
    int vector;

    (void) self;
    if (!ensure_api(env)) {
        return NULL;
    }
    jt = require_template(env, (int) jt_id);
    if (jt == NULL) {
        return NULL;
    }

    string_list_init(&list);
    for (vector = 0; vector <= 1; vector++) {
        names = NULL;
        clear_error(error, sizeof(error) - 1);
        if (vector) {
            rc = g_drmaa.get_vector_attribute_names(&names, error, sizeof(error) - 1);
        } else {
            rc = g_drmaa.get_attribute_names(&names, error, sizeof(error) - 1);
        }
        error[sizeof(error) - 1] = '\0';
        if (rc == DRMAA_ERRNO_SUCCESS) {
            rc = collect_attr_names(names, &list, error, sizeof(error) - 1);
        }
        if (names != NULL) {
            g_drmaa.release_attr_names(names);
        }
        if (rc != DRMAA_ERRNO_SUCCESS) {
            string_list_free(&list);
            throw_drmaa(env, rc, error, "Could not read job template attribute names");
            return NULL;
        }
    }

    result = to_string_array(env, &list);
    string_list_free(&list);
    return result;
}

JNIEXPORT jobjectArray JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeGetAttribute
  (JNIEnv *env, jobject self, jint jt_id, jstring name) {
    drmaa_job_template_t *jt;
    const char *name_utf = NULL;
    char error[ERROR_BUFFER_SIZE];
    int supported = 0;
    int is_vector;
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return NULL;
    }
    jt = require_template(env, (int) jt_id);
    if (jt == NULL) {
        return NULL;
    }
    if (!acquire_utf(env, name, &name_utf)) {
        return NULL;
    }
    if (name_utf == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Attribute name is null");
        return NULL;
    }

    is_vector = (strncmp(name_utf, "drmaa_v_", 8) == 0);
    if (!attribute_is_supported(env, name_utf, is_vector, &supported)) {
        release_utf(env, name, name_utf);
        return NULL;
    }
    if (!supported) {
        throw_unsupported(env, name_utf);
        release_utf(env, name, name_utf);
        return NULL;
    }

    if (is_vector) {
        drmaa_attr_values_t *values = NULL;
        string_list_t list;
        jobjectArray result;
        int collect_rc;

        clear_error(error, sizeof(error) - 1);
        rc = g_drmaa.get_vector_attribute(jt, name_utf, &values, error, sizeof(error) - 1);
        error[sizeof(error) - 1] = '\0';
        release_utf(env, name, name_utf);

        if (rc == DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE) {
            if (values != NULL) {
                g_drmaa.release_attr_values(values);
            }
            return NULL;
        }
        if (rc != DRMAA_ERRNO_SUCCESS) {
            if (values != NULL) {
                g_drmaa.release_attr_values(values);
            }
            throw_drmaa(env, rc, error, "drmaa_get_vector_attribute failed");
            return NULL;
        }

        string_list_init(&list);
        collect_rc = collect_attr_values(values, &list, error, sizeof(error) - 1);
        if (values != NULL) {
            g_drmaa.release_attr_values(values);
        }
        if (collect_rc != DRMAA_ERRNO_SUCCESS) {
            string_list_free(&list);
            throw_drmaa(env, collect_rc, error, "Could not read the vector attribute");
            return NULL;
        }
        result = to_string_array(env, &list);
        string_list_free(&list);
        return result;
    } else {
        char *value = (char *) malloc(ATTR_VALUE_FULL_BUFFER);
        jclass string_class;
        jobjectArray result;
        jstring jvalue;

        if (value == NULL) {
            release_utf(env, name, name_utf);
            throw_out_of_memory(env, "Out of memory while reading a scalar attribute");
            return NULL;
        }
        value[0] = '\0';
        value[ATTR_VALUE_FULL_BUFFER - 1] = '\0';
        clear_error(error, sizeof(error) - 1);
        rc = g_drmaa.get_attribute(jt, name_utf, value, ATTR_VALUE_FULL_BUFFER - 1,
                                   error, sizeof(error) - 1);
        error[sizeof(error) - 1] = '\0';
        value[ATTR_VALUE_FULL_BUFFER - 1] = '\0';
        release_utf(env, name, name_utf);

        if (rc == DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE) {
            free(value);
            return NULL;
        }
        if (rc != DRMAA_ERRNO_SUCCESS) {
            free(value);
            throw_drmaa(env, rc, error, "drmaa_get_attribute failed");
            return NULL;
        }

        string_class = (*env)->FindClass(env, "java/lang/String");
        if (string_class == NULL) {
            free(value);
            return NULL;
        }
        result = (*env)->NewObjectArray(env, 1, string_class, NULL);
        (*env)->DeleteLocalRef(env, string_class);
        if (result == NULL) {
            free(value);
            return NULL;
        }
        jvalue = (*env)->NewStringUTF(env, value);
        free(value);
        if (jvalue == NULL) {
            (*env)->DeleteLocalRef(env, result);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, result, 0, jvalue);
        (*env)->DeleteLocalRef(env, jvalue);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, result);
            return NULL;
        }
        return result;
    }
}

/* ------------------------------------------------------------------ */
/* Job control                                                         */
/* ------------------------------------------------------------------ */

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeControl
  (JNIEnv *env, jobject self, jstring job_id, jint action) {
    const char *job_utf = NULL;
    char error[ERROR_BUFFER_SIZE];
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return;
    }
    if (!acquire_utf(env, job_id, &job_utf)) {
        return;
    }
    if (job_utf == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Job id is null");
        return;
    }
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.control(job_utf, (int) action, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    release_utf(env, job_id, job_utf);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_control failed");
    }
}

JNIEXPORT jint JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeGetJobProgramStatus
  (JNIEnv *env, jobject self, jstring job_id) {
    const char *job_utf = NULL;
    char error[ERROR_BUFFER_SIZE];
    int status = DRMAA_PS_UNDETERMINED;
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return DRMAA_PS_UNDETERMINED;
    }
    if (!acquire_utf(env, job_id, &job_utf)) {
        return DRMAA_PS_UNDETERMINED;
    }
    if (job_utf == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Job id is null");
        return DRMAA_PS_UNDETERMINED;
    }
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.job_ps(job_utf, &status, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    release_utf(env, job_id, job_utf);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_job_ps failed");
        return DRMAA_PS_UNDETERMINED;
    }
    return (jint) status;
}

JNIEXPORT void JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeSynchronize
  (JNIEnv *env, jobject self, jobjectArray job_ids, jlong timeout, jboolean dispose) {
    const char **c_ids = NULL;
    jstring *elements = NULL;
    jsize length;
    jsize i;
    char error[ERROR_BUFFER_SIZE];
    int failed = 0;
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return;
    }
    if (job_ids == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Job id array is null");
        return;
    }
    length = (*env)->GetArrayLength(env, job_ids);
    if (length == 0) {
        return;
    }
    c_ids = (const char **) calloc((size_t) length + 1, sizeof(char *));
    elements = (jstring *) calloc((size_t) length, sizeof(jstring));
    if (c_ids == NULL || elements == NULL) {
        free(c_ids);
        free(elements);
        throw_out_of_memory(env, "Out of memory while reading job ids");
        return;
    }

    for (i = 0; i < length; i++) {
        jstring element = (jstring) (*env)->GetObjectArrayElement(env, job_ids, i);
        if (element == NULL) {
            throw_named(env, "java/lang/NullPointerException", "Job id is null");
            failed = 1;
            break;
        }
        elements[i] = element;
        c_ids[i] = (*env)->GetStringUTFChars(env, element, NULL);
        if (c_ids[i] == NULL) {
            failed = 1;
            break;
        }
    }

    if (!failed) {
        clear_error(error, sizeof(error) - 1);
        rc = g_drmaa.synchronize(c_ids, (signed long) timeout,
                                 dispose ? 1 : 0, error, sizeof(error) - 1);
        error[sizeof(error) - 1] = '\0';
    } else {
        rc = DRMAA_ERRNO_SUCCESS;
    }

    for (i = 0; i < length; i++) {
        if (elements[i] != NULL && c_ids[i] != NULL) {
            (*env)->ReleaseStringUTFChars(env, elements[i], c_ids[i]);
        }
        if (elements[i] != NULL) {
            (*env)->DeleteLocalRef(env, elements[i]);
        }
    }
    free(c_ids);
    free(elements);

    if (!failed && rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_synchronize failed");
    }
}

/* ------------------------------------------------------------------ */
/* Wait and job status classification                                  */
/* ------------------------------------------------------------------ */

static int classify_status(JNIEnv *env, int stat, int *packed,
                           char *signal, size_t signal_len) {
    char error[ERROR_BUFFER_SIZE];
    int flag = 0;
    int value = 0;
    int rc;

    *packed = 0;
    if (signal_len > 0) {
        signal[0] = '\0';
    }

    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.wifexited(&flag, stat, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_wifexited failed");
        return 0;
    }
    if (flag) {
        *packed |= STATUS_EXITED;
        clear_error(error, sizeof(error) - 1);
        rc = g_drmaa.wexitstatus(&value, stat, error, sizeof(error) - 1);
        error[sizeof(error) - 1] = '\0';
        if (rc != DRMAA_ERRNO_SUCCESS) {
            throw_drmaa(env, rc, error, "drmaa_wexitstatus failed");
            return 0;
        }
        *packed |= ((value & STATUS_EXIT_MASK) << STATUS_EXIT_SHIFT);
    }

    flag = 0;
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.wifsignaled(&flag, stat, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_wifsignaled failed");
        return 0;
    }
    if (flag) {
        *packed |= STATUS_SIGNALED;
        if (signal_len > 0) {
            clear_error(error, sizeof(error) - 1);
            rc = g_drmaa.wtermsig(signal, signal_len, stat, error, sizeof(error) - 1);
            error[sizeof(error) - 1] = '\0';
            signal[signal_len] = '\0';
            if (rc != DRMAA_ERRNO_SUCCESS) {
                throw_drmaa(env, rc, error, "drmaa_wtermsig failed");
                return 0;
            }
        }
    }

    flag = 0;
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.wcoredump(&flag, stat, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_wcoredump failed");
        return 0;
    }
    if (flag) {
        *packed |= STATUS_COREDUMP;
    }

    flag = 0;
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.wifaborted(&flag, stat, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    if (rc != DRMAA_ERRNO_SUCCESS) {
        throw_drmaa(env, rc, error, "drmaa_wifaborted failed");
        return 0;
    }
    if (flag) {
        *packed |= STATUS_ABORTED;
    }

    return 1;
}

JNIEXPORT jobject JNICALL Java_com_sun_grid_drmaa_SessionImpl_nativeWait
  (JNIEnv *env, jobject self, jstring job_id, jlong timeout) {
    const char *job_utf = NULL;
    char error[ERROR_BUFFER_SIZE];
    char job_id_out[JOB_ID_BUFFER_SIZE];
    char signal[SIGNAL_BUFFER_SIZE];
    drmaa_attr_values_t *rusage = NULL;
    string_list_t list;
    jobjectArray rusage_array = NULL;
    jstring j_job_id = NULL;
    jstring j_signal = NULL;
    jclass info_class = NULL;
    jmethodID constructor = NULL;
    jobject info = NULL;
    int stat = 0;
    int packed = 0;
    int has_rusage = 0;
    int rc;

    (void) self;
    if (!ensure_api(env)) {
        return NULL;
    }
    if (!acquire_utf(env, job_id, &job_utf)) {
        return NULL;
    }
    if (job_utf == NULL) {
        throw_named(env, "java/lang/NullPointerException", "Job id is null");
        return NULL;
    }

    job_id_out[0] = '\0';
    job_id_out[sizeof(job_id_out) - 1] = '\0';
    clear_error(error, sizeof(error) - 1);
    rc = g_drmaa.wait(job_utf, job_id_out, sizeof(job_id_out) - 1, &stat,
                      (signed long) timeout, &rusage, error, sizeof(error) - 1);
    error[sizeof(error) - 1] = '\0';
    job_id_out[sizeof(job_id_out) - 1] = '\0';

    if (rc == DRMAA_ERRNO_NO_RUSAGE) {
        /*
         * Some backends submit jobs that provide no resource usage.  The job
         * itself still completed, so report it with null resource usage.
         */
        has_rusage = 0;
        rc = DRMAA_ERRNO_SUCCESS;
    } else if (rc == DRMAA_ERRNO_SUCCESS) {
        has_rusage = 1;
    } else {
        release_utf(env, job_id, job_utf);
        if (rusage != NULL) {
            g_drmaa.release_attr_values(rusage);
        }
        throw_drmaa(env, rc, error, "drmaa_wait failed");
        return NULL;
    }
    release_utf(env, job_id, job_utf);

    string_list_init(&list);
    if (has_rusage && rusage != NULL) {
        int collect_rc = collect_attr_values(rusage, &list, error, sizeof(error) - 1);
        if (collect_rc != DRMAA_ERRNO_SUCCESS) {
            g_drmaa.release_attr_values(rusage);
            string_list_free(&list);
            throw_drmaa(env, collect_rc, error, "Could not read resource usage");
            return NULL;
        }
    }
    if (rusage != NULL) {
        g_drmaa.release_attr_values(rusage);
    }

    if (!classify_status(env, stat, &packed, signal, sizeof(signal) - 1)) {
        string_list_free(&list);
        return NULL;
    }

    if (has_rusage) {
        rusage_array = to_string_array(env, &list);
        if (rusage_array == NULL) {
            string_list_free(&list);
            return NULL;
        }
    }
    string_list_free(&list);

    j_job_id = (*env)->NewStringUTF(env, job_id_out);
    j_signal = (*env)->NewStringUTF(env, signal);
    if (j_job_id == NULL || j_signal == NULL) {
        goto cleanup;
    }

    info_class = (*env)->FindClass(env, "com/sun/grid/drmaa/JobInfoImpl");
    if (info_class == NULL) {
        goto cleanup;
    }
    constructor = (*env)->GetMethodID(env, info_class, "<init>",
            "(Ljava/lang/String;I[Ljava/lang/String;Ljava/lang/String;)V");
    if (constructor == NULL) {
        goto cleanup;
    }
    info = (*env)->NewObject(env, info_class, constructor,
                             j_job_id, (jint) packed, rusage_array, j_signal);

cleanup:
    if (info_class != NULL) {
        (*env)->DeleteLocalRef(env, info_class);
    }
    if (j_job_id != NULL) {
        (*env)->DeleteLocalRef(env, j_job_id);
    }
    if (j_signal != NULL) {
        (*env)->DeleteLocalRef(env, j_signal);
    }
    if (rusage_array != NULL) {
        (*env)->DeleteLocalRef(env, rusage_array);
    }
    return info;
}
