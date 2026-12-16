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

/*
 * In-memory DRMAA C version 1 backend used only by the JUnit tests.
 *
 * It implements the same "client-side" DRMAA API surface as slurm-drmaa and
 * SGE libdrmaa, including slurm-drmaa's behavior of returning empty values
 * for unset template attributes and DRMAA_ERRNO_NO_MORE_ELEMENTS (25) from
 * iterator functions.
 *
 * Behavior hints are passed through the native specification attribute:
 *
 *   --stub-error=N       make run_job/run_bulk_jobs fail with DRMAA error N
 *   --stub-exit=N        job exits normally with status N (default 0)
 *   --stub-signal=TERM   job is terminated by a signal (name without SIG)
 *   --stub-core          job created a core file
 *   --stub-abort         job was aborted before it ran
 *   --stub-no-rusage     drmaa_wait returns DRMAA_ERRNO_NO_RUSAGE
 *   --stub-pending       job is queued; wait(timeout=0) returns EXIT_TIMEOUT
 *
 * Test hook: when the environment variable DRMAA_STUB_TEST_PLUGIN names a
 * shared library, drmaa_init() loads it with dlopen(RTLD_NOW) and calls its
 * drmaa_stub_plugin_probe().  The plugin has an unresolved reference to the
 * stub, so it loads only when the stub was opened with RTLD_GLOBAL.
 */

#define _POSIX_C_SOURCE 200809L

#include <dlfcn.h>
#include <errno.h>
#include <limits.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "drmaa_api.h"

/* ------------------------------------------------------------------ */
/* Attributes                                                          */
/* ------------------------------------------------------------------ */

static const char *const SCALAR_ATTRS[] = {
    "drmaa_remote_command",
    "drmaa_js_state",
    "drmaa_wd",
    "drmaa_job_category",
    "drmaa_native_specification",
    "drmaa_block_email",
    "drmaa_start_time",
    "drmaa_job_name",
    "drmaa_input_path",
    "drmaa_output_path",
    "drmaa_error_path",
    "drmaa_join_files",
    "drmaa_wct_hlimit",
    NULL
};

static const char *const VECTOR_ATTRS[] = {
    "drmaa_v_argv",
    "drmaa_v_env",
    "drmaa_v_email",
    NULL
};

#define SCALAR_COUNT 13
#define VECTOR_COUNT 3

struct drmaa_job_template_s {
    char *scalars[SCALAR_COUNT];
    char **vectors[VECTOR_COUNT];
    size_t vector_counts[VECTOR_COUNT];
};

struct drmaa_attr_names_s {
    char **items;
    size_t count;
    size_t pos;
};

struct drmaa_attr_values_s {
    char **items;
    size_t count;
    size_t pos;
};

struct drmaa_job_ids_s {
    char **items;
    size_t count;
    size_t pos;
};

/* ------------------------------------------------------------------ */
/* Global stub state                                                   */
/* ------------------------------------------------------------------ */

static int g_active = 0;
static int g_session_number = 0;
static char g_session_contact[128] = "";
static int g_job_counter = 0;
/*
 * Normally slurm-drmaa's DRMAA_ERRNO_NO_MORE_ELEMENTS (25).  Contact string
 * "stub-sge-mode" selects SGE's DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE (14) so
 * the bridge's SGE iterator handling is exercised by the tests.
 */
static int g_iteration_end_code = DRMAA_ERRNO_NO_MORE_ELEMENTS;

typedef struct stub_job_s {
    char id[64];
    int state;
    int done;
    int reaped;
    int pending;
    int stat;
    int no_rusage;
} stub_job_t;

static stub_job_t *g_jobs = NULL;
static size_t g_job_count = 0;
static size_t g_job_capacity = 0;

/* Stub private stat encoding; decoded by the stub's drmaa_w* functions. */
#define STUB_STAT_EXITED       0x001
#define STUB_STAT_SIGNALED     0x002
#define STUB_STAT_CORE         0x004
#define STUB_STAT_ABORTED      0x008
#define STUB_STAT_EXIT_SHIFT   4
#define STUB_STAT_SIGNAL_SHIFT 12
#define STUB_STAT_EXIT_MASK    0xFF
#define STUB_STAT_SIGNAL_MASK  0xFF

/* ------------------------------------------------------------------ */
/* Helpers                                                             */
/* ------------------------------------------------------------------ */

static void copy_out(char *dst, size_t dst_len, const char *src) {
    if (dst == NULL || dst_len == 0) {
        return;
    }
    if (src == NULL) {
        src = "";
    }
    snprintf(dst, dst_len, "%s", src);
    dst[dst_len - 1] = '\0';
}

static char *dup_string(const char *src) {
    size_t len;
    char *copy;

    if (src == NULL) {
        return NULL;
    }
    len = strlen(src);
    copy = (char *) malloc(len + 1);
    if (copy != NULL) {
        memcpy(copy, src, len + 1);
    }
    return copy;
}

static int fail(char *error, size_t error_len, int code, const char *message) {
    copy_out(error, error_len, message);
    return code;
}

static int fail_code(char *error, size_t error_len, int code) {
    char message[128];
    snprintf(message, sizeof(message), "stub: DRMAA error %d", code);
    return fail(error, error_len, code, message);
}

/* Exported for native/test/stub_global_plugin.c. */
int drmaa_stub_global_probe_symbol(void) {
    return 4242;
}

static int load_test_plugin(char *error_diagnosis, size_t error_diag_len) {
    const char *plugin_path = getenv("DRMAA_STUB_TEST_PLUGIN");
    void *handle;
    void *symbol;
    int (*probe)(void) = NULL;
    char message[512];
    const char *detail;

    if (plugin_path == NULL || plugin_path[0] == '\0') {
        return DRMAA_ERRNO_SUCCESS;
    }
    dlerror();
    handle = dlopen(plugin_path, RTLD_NOW | RTLD_LOCAL);
    if (handle == NULL) {
        detail = dlerror();
        snprintf(message, sizeof(message),
                 "stub: could not load test plugin %s: %s",
                 plugin_path, detail != NULL ? detail : "unknown dlopen error");
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_DRMS_INIT_FAILED, message);
    }
    dlerror();
    symbol = dlsym(handle, "drmaa_stub_plugin_probe");
    if (symbol == NULL) {
        detail = dlerror();
        snprintf(message, sizeof(message),
                 "stub: test plugin %s has no probe symbol: %s",
                 plugin_path, detail != NULL ? detail : "not found");
        dlclose(handle);
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_DRMS_INIT_FAILED, message);
    }
    memcpy(&probe, &symbol, sizeof(probe));
    if (probe() != 1) {
        snprintf(message, sizeof(message),
                 "stub: test plugin %s probe returned an unexpected value",
                 plugin_path);
        dlclose(handle);
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_DRMS_INIT_FAILED, message);
    }
    /* Keep the plugin loaded for the rest of the process. */
    return DRMAA_ERRNO_SUCCESS;
}

static int find_name(const char *const *names, const char *name) {
    int i;
    if (name == NULL) {
        return -1;
    }
    for (i = 0; names[i] != NULL; i++) {
        if (strcmp(names[i], name) == 0) {
            return i;
        }
    }
    return -1;
}

static void free_vector(char **values, size_t count) {
    size_t i;
    if (values == NULL) {
        return;
    }
    for (i = 0; i < count; i++) {
        free(values[i]);
    }
    free(values);
}

static void release_template(drmaa_job_template_t *jt) {
    int i;
    if (jt == NULL) {
        return;
    }
    for (i = 0; i < SCALAR_COUNT; i++) {
        free(jt->scalars[i]);
    }
    for (i = 0; i < VECTOR_COUNT; i++) {
        free_vector(jt->vectors[i], jt->vector_counts[i]);
    }
    free(jt);
}

static void clear_jobs(void) {
    free(g_jobs);
    g_jobs = NULL;
    g_job_count = 0;
    g_job_capacity = 0;
}

static stub_job_t *add_job(void) {
    stub_job_t *job;

    if (g_job_count == g_job_capacity) {
        size_t new_capacity = (g_job_capacity == 0) ? 16 : g_job_capacity * 2;
        stub_job_t *new_jobs;

        if (new_capacity > 1000000) {
            return NULL;
        }
        new_jobs = (stub_job_t *) realloc(g_jobs, new_capacity * sizeof(stub_job_t));
        if (new_jobs == NULL) {
            return NULL;
        }
        g_jobs = new_jobs;
        g_job_capacity = new_capacity;
    }
    job = &g_jobs[g_job_count++];
    memset(job, 0, sizeof(*job));
    return job;
}

static int find_job_index(const char *job_id) {
    size_t i;
    if (job_id == NULL) {
        return -1;
    }
    for (i = 0; i < g_job_count; i++) {
        if (!g_jobs[i].reaped && strcmp(g_jobs[i].id, job_id) == 0) {
            return (int) i;
        }
    }
    return -1;
}

static int find_first_live_job(void) {
    size_t i;
    for (i = 0; i < g_job_count; i++) {
        if (!g_jobs[i].reaped) {
            return (int) i;
        }
    }
    return -1;
}

/* ------------------------------------------------------------------ */
/* Iterators                                                           */
/* ------------------------------------------------------------------ */

static char **copy_name_array(const char *const *names, size_t *count_out) {
    size_t count = 0;
    size_t i;
    char **items;

    while (names[count] != NULL) {
        count++;
    }
    items = (char **) calloc(count > 0 ? count : 1, sizeof(char *));
    if (items == NULL) {
        return NULL;
    }
    for (i = 0; i < count; i++) {
        items[i] = dup_string(names[i]);
        if (items[i] == NULL) {
            free_vector(items, count);
            return NULL;
        }
    }
    *count_out = count;
    return items;
}

static int make_names_iterator(const char *const *names, drmaa_attr_names_t **out) {
    drmaa_attr_names_t *iter;
    size_t count = 0;
    char **items = copy_name_array(names, &count);

    if (items == NULL) {
        return DRMAA_ERRNO_NO_MEMORY;
    }
    iter = (drmaa_attr_names_t *) calloc(1, sizeof(*iter));
    if (iter == NULL) {
        free_vector(items, count);
        return DRMAA_ERRNO_NO_MEMORY;
    }
    iter->items = items;
    iter->count = count;
    iter->pos = 0;
    *out = iter;
    return DRMAA_ERRNO_SUCCESS;
}

static int next_item(char **items, size_t count, size_t *pos,
                     char *value, size_t value_len) {
    if (items == NULL || pos == NULL || value == NULL || value_len == 0) {
        return DRMAA_ERRNO_INVALID_ARGUMENT;
    }
    if (*pos >= count) {
        return g_iteration_end_code;
    }
    copy_out(value, value_len, items[*pos]);
    (*pos)++;
    return DRMAA_ERRNO_SUCCESS;
}

static int make_values_iterator(char **items, size_t count, drmaa_attr_values_t **out) {
    drmaa_attr_values_t *iter = (drmaa_attr_values_t *) calloc(1, sizeof(*iter));
    if (iter == NULL) {
        free_vector(items, count);
        return DRMAA_ERRNO_NO_MEMORY;
    }
    iter->items = items;
    iter->count = count;
    iter->pos = 0;
    *out = iter;
    return DRMAA_ERRNO_SUCCESS;
}

/* ------------------------------------------------------------------ */
/* Native specification options                                        */
/* ------------------------------------------------------------------ */

typedef struct stub_options_s {
    int error_code;
    int has_exit;
    int exit_code;
    int has_signal;
    int signal_number;
    int core;
    int aborted;
    int no_rusage;
    int pending;
} stub_options_t;

static const struct {
    int number;
    const char *name;
} STUB_SIGNALS[] = {
    {1, "HUP"}, {2, "INT"}, {3, "QUIT"}, {6, "ABRT"}, {9, "KILL"},
    {10, "USR1"}, {11, "SEGV"}, {12, "USR2"}, {13, "PIPE"},
    {14, "ALRM"}, {15, "TERM"}, {0, NULL}
};

static int signal_number_from_name(const char *name) {
    int i;
    if (name == NULL) {
        return 15;
    }
    if (strncmp(name, "SIG", 3) == 0) {
        name += 3;
    }
    for (i = 0; STUB_SIGNALS[i].name != NULL; i++) {
        if (strcmp(STUB_SIGNALS[i].name, name) == 0) {
            return STUB_SIGNALS[i].number;
        }
    }
    return 15;
}

static const char *signal_name_from_number(int number) {
    int i;
    for (i = 0; STUB_SIGNALS[i].name != NULL; i++) {
        if (STUB_SIGNALS[i].number == number) {
            return STUB_SIGNALS[i].name;
        }
    }
    return "TERM";
}

static void parse_options(const char *spec, stub_options_t *options) {
    char *copy;
    char *save = NULL;
    char *token;

    memset(options, 0, sizeof(*options));
    options->signal_number = 15;
    if (spec == NULL || spec[0] == '\0') {
        return;
    }
    copy = dup_string(spec);
    if (copy == NULL) {
        return;
    }
    for (token = strtok_r(copy, " \t\r\n", &save); token != NULL;
            token = strtok_r(NULL, " \t\r\n", &save)) {
        if (strncmp(token, "--stub-error=", 13) == 0) {
            options->error_code = (int) strtol(token + 13, NULL, 10);
        } else if (strncmp(token, "--stub-exit=", 12) == 0) {
            options->has_exit = 1;
            options->exit_code = (int) strtol(token + 12, NULL, 10);
        } else if (strncmp(token, "--stub-signal=", 14) == 0) {
            options->has_signal = 1;
            options->signal_number = signal_number_from_name(token + 14);
        } else if (strcmp(token, "--stub-core") == 0) {
            options->core = 1;
        } else if (strcmp(token, "--stub-abort") == 0) {
            options->aborted = 1;
        } else if (strcmp(token, "--stub-no-rusage") == 0) {
            options->no_rusage = 1;
        } else if (strcmp(token, "--stub-pending") == 0) {
            options->pending = 1;
        }
    }
    free(copy);
}

static int build_job_stat(const stub_options_t *options) {
    int stat = 0;
    int has_terminal = options->has_exit || options->has_signal || options->aborted;

    if (options->has_exit) {
        stat |= STUB_STAT_EXITED;
        stat |= ((options->exit_code & STUB_STAT_EXIT_MASK) << STUB_STAT_EXIT_SHIFT);
    }
    if (options->has_signal) {
        stat |= STUB_STAT_SIGNALED;
        stat |= ((options->signal_number & STUB_STAT_SIGNAL_MASK) << STUB_STAT_SIGNAL_SHIFT);
    }
    if (options->aborted) {
        stat |= STUB_STAT_ABORTED;
    }
    if (options->core) {
        stat |= STUB_STAT_CORE;
    }
    if (!has_terminal) {
        stat = STUB_STAT_EXITED;
    }
    return stat;
}

static int create_job(const drmaa_job_template_t *jt, const stub_options_t *options,
                      char *job_id, size_t job_id_len, char *error, size_t error_len) {
    stub_job_t *job;
    int js_state_index = find_name(SCALAR_ATTRS, "drmaa_js_state");
    const char *js_state = (jt != NULL) ? jt->scalars[js_state_index] : NULL;
    int job_state = DRMAA_PS_RUNNING;

    if (options->pending) {
        job_state = DRMAA_PS_QUEUED_ACTIVE;
    } else if (js_state != NULL && strcmp(js_state, DRMAA_SUBMISSION_STATE_HOLD) == 0) {
        job_state = DRMAA_PS_SYSTEM_ON_HOLD;
    }

    job = add_job();
    if (job == NULL) {
        return fail_code(error, error_len, DRMAA_ERRNO_NO_MEMORY);
    }
    g_job_counter++;
    snprintf(job->id, sizeof(job->id), "stub-%d", g_job_counter);
    job->state = job_state;
    job->done = 0;
    job->reaped = 0;
    job->pending = options->pending;
    job->stat = build_job_stat(options);
    job->no_rusage = options->no_rusage;
    copy_out(job_id, job_id_len, job->id);
    return DRMAA_ERRNO_SUCCESS;
}

static void complete_job(stub_job_t *job) {
    int exited_ok;

    if (job->done) {
        return;
    }
    job->done = 1;
    exited_ok = (job->stat & STUB_STAT_EXITED) != 0
             && (job->stat & STUB_STAT_SIGNALED) == 0
             && (job->stat & STUB_STAT_ABORTED) == 0
             && ((job->stat >> STUB_STAT_EXIT_SHIFT) & STUB_STAT_EXIT_MASK) == 0;
    job->state = exited_ok ? DRMAA_PS_DONE : DRMAA_PS_FAILED;
}

/* ------------------------------------------------------------------ */
/* Lifecycle                                                           */
/* ------------------------------------------------------------------ */

int drmaa_init(const char *contact, char *error_diagnosis, size_t error_diag_len) {
    if (g_active) {
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_ALREADY_ACTIVE_SESSION,
                    "stub: a session is already active");
    }
    if (contact != NULL && strcmp(contact, "stub-invalid-contact") == 0) {
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_INVALID_CONTACT_STRING,
                    "stub: invalid contact string");
    }
    {
        int plugin_rc = load_test_plugin(error_diagnosis, error_diag_len);
        if (plugin_rc != DRMAA_ERRNO_SUCCESS) {
            return plugin_rc;
        }
    }
    clear_jobs();
    g_job_counter = 0;
    g_iteration_end_code = DRMAA_ERRNO_NO_MORE_ELEMENTS;
    if (contact != NULL && strcmp(contact, "stub-sge-mode") == 0) {
        g_iteration_end_code = DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE;
    }
    g_session_number++;
    snprintf(g_session_contact, sizeof(g_session_contact),
             "session=stub-%d", g_session_number);
    g_active = 1;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_exit(char *error_diagnosis, size_t error_diag_len) {
    if (!g_active) {
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_NO_ACTIVE_SESSION,
                    "stub: no active session");
    }
    g_active = 0;
    clear_jobs();
    g_session_contact[0] = '\0';
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

const char *drmaa_strerror(int drmaa_errno) {
    switch (drmaa_errno) {
        case DRMAA_ERRNO_SUCCESS: return "Success";
        case DRMAA_ERRNO_INTERNAL_ERROR: return "Internal error";
        case DRMAA_ERRNO_DRM_COMMUNICATION_FAILURE: return "DRM communication failure";
        case DRMAA_ERRNO_AUTH_FAILURE: return "Authorization failure";
        case DRMAA_ERRNO_INVALID_ARGUMENT: return "Invalid argument";
        case DRMAA_ERRNO_NO_ACTIVE_SESSION: return "No active session";
        case DRMAA_ERRNO_NO_MEMORY: return "Out of memory";
        case DRMAA_ERRNO_INVALID_CONTACT_STRING: return "Invalid contact string";
        case DRMAA_ERRNO_DEFAULT_CONTACT_STRING_ERROR: return "Default contact string error";
        case DRMAA_ERRNO_NO_DEFAULT_CONTACT_STRING_SELECTED: return "No default contact string";
        case DRMAA_ERRNO_DRMS_INIT_FAILED: return "DRM system initialization failed";
        case DRMAA_ERRNO_ALREADY_ACTIVE_SESSION: return "Already active session";
        case DRMAA_ERRNO_DRMS_EXIT_ERROR: return "DRM system exit error";
        case DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT: return "Invalid attribute format";
        case DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE: return "Invalid attribute value";
        case DRMAA_ERRNO_CONFLICTING_ATTRIBUTE_VALUES: return "Conflicting attribute values";
        case DRMAA_ERRNO_TRY_LATER: return "Try later";
        case DRMAA_ERRNO_DENIED_BY_DRM: return "Denied by DRM";
        case DRMAA_ERRNO_INVALID_JOB: return "Invalid job";
        case DRMAA_ERRNO_RESUME_INCONSISTENT_STATE: return "Resume inconsistent state";
        case DRMAA_ERRNO_SUSPEND_INCONSISTENT_STATE: return "Suspend inconsistent state";
        case DRMAA_ERRNO_HOLD_INCONSISTENT_STATE: return "Hold inconsistent state";
        case DRMAA_ERRNO_RELEASE_INCONSISTENT_STATE: return "Release inconsistent state";
        case DRMAA_ERRNO_EXIT_TIMEOUT: return "Exit timeout";
        case DRMAA_ERRNO_NO_RUSAGE: return "No resource usage";
        case DRMAA_ERRNO_NO_MORE_ELEMENTS: return "No more elements";
        default: return "Unknown DRMAA error";
    }
}

int drmaa_get_contact(char *contact, size_t contact_len,
                      char *error_diagnosis, size_t error_diag_len) {
    copy_out(contact, contact_len, g_active ? g_session_contact : "");
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_version(unsigned int *major, unsigned int *minor,
                  char *error_diagnosis, size_t error_diag_len) {
    if (major != NULL) {
        *major = 1;
    }
    if (minor != NULL) {
        *minor = 0;
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_DRM_system(char *drm_system, size_t drm_system_len,
                         char *error_diagnosis, size_t error_diag_len) {
    copy_out(drm_system, drm_system_len, "STUB SLURM 0.0");
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_DRMAA_implementation(char *drmaa_impl, size_t drmaa_impl_len,
                                   char *error_diagnosis, size_t error_diag_len) {
    copy_out(drmaa_impl, drmaa_impl_len, "DRMAA for Slurm (stub) 1.0");
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

/* ------------------------------------------------------------------ */
/* Job templates                                                       */
/* ------------------------------------------------------------------ */

int drmaa_allocate_job_template(drmaa_job_template_t **jt,
                                char *error_diagnosis, size_t error_diag_len) {
    drmaa_job_template_t *created;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    created = (drmaa_job_template_t *) calloc(1, sizeof(*created));
    if (created == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
    }
    *jt = created;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_delete_job_template(drmaa_job_template_t *jt,
                              char *error_diagnosis, size_t error_diag_len) {
    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    release_template(jt);
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

static int valid_time_limit(const char *value) {
    size_t i;
    int colons = 0;
    int digits = 0;

    if (value == NULL || value[0] == '\0') {
        return 0;
    }
    for (i = 0; value[i] != '\0'; i++) {
        if (value[i] == ':') {
            colons++;
            if (colons > 2 || digits == 0) {
                return 0;
            }
            digits = 0;
        } else if (value[i] >= '0' && value[i] <= '9') {
            digits++;
        } else {
            return 0;
        }
    }
    return digits > 0;
}

int drmaa_set_attribute(drmaa_job_template_t *jt, const char *name, const char *value,
                        char *error_diagnosis, size_t error_diag_len) {
    int index;
    char *copy;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL || name == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    index = find_name(SCALAR_ATTRS, name);
    if (index < 0) {
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE,
                    "stub: attribute is not a supported scalar attribute");
    }

    if (value != NULL) {
        if (strcmp(name, "drmaa_block_email") == 0) {
            if (strcmp(value, "0") != 0 && strcmp(value, "1") != 0) {
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT);
            }
        } else if (strcmp(name, "drmaa_join_files") == 0) {
            if (strcmp(value, "y") != 0 && strcmp(value, "n") != 0) {
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT);
            }
        } else if (strcmp(name, "drmaa_js_state") == 0) {
            if (strcmp(value, DRMAA_SUBMISSION_STATE_ACTIVE) != 0
                    && strcmp(value, DRMAA_SUBMISSION_STATE_HOLD) != 0) {
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE);
            }
        } else if (strcmp(name, "drmaa_wct_hlimit") == 0) {
            if (!valid_time_limit(value)) {
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT);
            }
        } else if (strcmp(name, "drmaa_job_name") == 0) {
            if (strchr(value, ' ') != NULL) {
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE);
            }
        }
    }

    if (value == NULL) {
        free(jt->scalars[index]);
        jt->scalars[index] = NULL;
    } else {
        copy = dup_string(value);
        if (copy == NULL) {
            return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
        }
        free(jt->scalars[index]);
        jt->scalars[index] = copy;
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_attribute(drmaa_job_template_t *jt, const char *name,
                        char *value, size_t value_len,
                        char *error_diagnosis, size_t error_diag_len) {
    int index;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL || name == NULL || value == NULL || value_len == 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    index = find_name(SCALAR_ATTRS, name);
    if (index < 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    /* slurm-drmaa reports an unset scalar as an empty string. */
    copy_out(value, value_len, jt->scalars[index] != NULL ? jt->scalars[index] : "");
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_set_vector_attribute(drmaa_job_template_t *jt, const char *name,
                               const char *value[],
                               char *error_diagnosis, size_t error_diag_len) {
    int index;
    size_t count = 0;
    size_t i;
    char **items = NULL;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL || name == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    index = find_name(VECTOR_ATTRS, name);
    if (index < 0) {
        return fail(error_diagnosis, error_diag_len,
                    DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE,
                    "stub: attribute is not a supported vector attribute");
    }

    if (value != NULL) {
        while (value[count] != NULL) {
            count++;
            if (count > 100000) {
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ARGUMENT);
            }
        }
        if (count > 0) {
            items = (char **) calloc(count, sizeof(char *));
            if (items == NULL) {
                return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
            }
            for (i = 0; i < count; i++) {
                items[i] = dup_string(value[i]);
                if (items[i] == NULL) {
                    free_vector(items, count);
                    return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
                }
            }
        }
    }

    free_vector(jt->vectors[index], jt->vector_counts[index]);
    jt->vectors[index] = items;
    jt->vector_counts[index] = count;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_vector_attribute(drmaa_job_template_t *jt, const char *name,
                               drmaa_attr_values_t **values,
                               char *error_diagnosis, size_t error_diag_len) {
    int index;
    size_t count;
    size_t i;
    char **items;
    int rc;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL || name == NULL || values == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    index = find_name(VECTOR_ATTRS, name);
    if (index < 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    count = jt->vector_counts[index];
    items = (char **) calloc(count > 0 ? count : 1, sizeof(char *));
    if (items == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
    }
    for (i = 0; i < count; i++) {
        items[i] = dup_string(jt->vectors[index][i]);
        if (items[i] == NULL) {
            free_vector(items, count);
            return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
        }
    }
    rc = make_values_iterator(items, count, values);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        return fail_code(error_diagnosis, error_diag_len, rc);
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_attribute_names(drmaa_attr_names_t **values,
                              char *error_diagnosis, size_t error_diag_len) {
    int rc;
    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (values == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    rc = make_names_iterator(SCALAR_ATTRS, values);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        return fail_code(error_diagnosis, error_diag_len, rc);
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_vector_attribute_names(drmaa_attr_names_t **values,
                                     char *error_diagnosis, size_t error_diag_len) {
    int rc;
    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (values == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    rc = make_names_iterator(VECTOR_ATTRS, values);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        return fail_code(error_diagnosis, error_diag_len, rc);
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_get_next_attr_name(drmaa_attr_names_t *values, char *value, size_t value_len) {
    if (values == NULL) {
        return DRMAA_ERRNO_INVALID_ARGUMENT;
    }
    return next_item(values->items, values->count, &values->pos, value, value_len);
}

int drmaa_get_next_attr_value(drmaa_attr_values_t *values, char *value, size_t value_len) {
    if (values == NULL) {
        return DRMAA_ERRNO_INVALID_ARGUMENT;
    }
    return next_item(values->items, values->count, &values->pos, value, value_len);
}

int drmaa_get_next_job_id(drmaa_job_ids_t *values, char *value, size_t value_len) {
    if (values == NULL) {
        return DRMAA_ERRNO_INVALID_ARGUMENT;
    }
    return next_item(values->items, values->count, &values->pos, value, value_len);
}

void drmaa_release_attr_names(drmaa_attr_names_t *values) {
    if (values == NULL) {
        return;
    }
    free_vector(values->items, values->count);
    free(values);
}

void drmaa_release_attr_values(drmaa_attr_values_t *values) {
    if (values == NULL) {
        return;
    }
    free_vector(values->items, values->count);
    free(values);
}

void drmaa_release_job_ids(drmaa_job_ids_t *values) {
    if (values == NULL) {
        return;
    }
    free_vector(values->items, values->count);
    free(values);
}

/* ------------------------------------------------------------------ */
/* Submission                                                          */
/* ------------------------------------------------------------------ */

static int valid_start_time(const char *value) {
    size_t i;
    int has_colon = 0;
    int has_digit = 0;

    if (value == NULL || value[0] == '\0') {
        return 0;
    }
    for (i = 0; value[i] != '\0'; i++) {
        unsigned char c = (unsigned char) value[i];
        if (c == ':') {
            has_colon = 1;
        } else if (c >= '0' && c <= '9') {
            has_digit = 1;
        } else if (strchr("/ +-.TZtz", (int) c) == NULL) {
            return 0;
        }
    }
    return has_colon && has_digit;
}

/*
 * Mirrors validations slurm-drmaa performs while building the job
 * description: start times use the DRMAA date/time syntax and file paths
 * must have the host:path colon form.
 */
static int validate_template_submission(const drmaa_job_template_t *jt,
                                        char *error, size_t error_len) {
    static const char *const PATH_ATTRS[] = {
        "drmaa_input_path", "drmaa_output_path", "drmaa_error_path", NULL
    };
    int i;
    const char *value;

    if (jt == NULL) {
        return DRMAA_ERRNO_SUCCESS;
    }
    value = jt->scalars[find_name(SCALAR_ATTRS, "drmaa_start_time")];
    if (value != NULL && !valid_start_time(value)) {
        return fail(error, error_len, DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT,
                    "stub: invalid drmaa_start_time format");
    }
    for (i = 0; PATH_ATTRS[i] != NULL; i++) {
        value = jt->scalars[find_name(SCALAR_ATTRS, PATH_ATTRS[i])];
        if (value != NULL && strchr(value, ':') == NULL) {
            return fail(error, error_len, DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT,
                        "stub: slurm-drmaa file paths need a host:path colon");
        }
    }
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_run_job(char *job_id, size_t job_id_len, const drmaa_job_template_t *jt,
                  char *error_diagnosis, size_t error_diag_len) {
    stub_options_t options;
    int spec_index;
    const char *spec;
    int rc;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jt == NULL || job_id == NULL || job_id_len == 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    spec_index = find_name(SCALAR_ATTRS, "drmaa_native_specification");
    spec = jt->scalars[spec_index];
    parse_options(spec, &options);
    if (options.error_code != 0) {
        return fail_code(error_diagnosis, error_diag_len, options.error_code);
    }
    rc = validate_template_submission(jt, error_diagnosis, error_diag_len);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        return rc;
    }
    rc = create_job(jt, &options, job_id, job_id_len, error_diagnosis, error_diag_len);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        return rc;
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_run_bulk_jobs(drmaa_job_ids_t **jobids, const drmaa_job_template_t *jt,
                        int start, int end, int incr,
                        char *error_diagnosis, size_t error_diag_len) {
    stub_options_t options;
    int spec_index;
    const char *spec;
    long long count;
    long long i;
    char **ids;
    size_t index = 0;
    drmaa_job_ids_t *iter;
    int rc;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (jobids == NULL || jt == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    spec_index = find_name(SCALAR_ATTRS, "drmaa_native_specification");
    spec = jt->scalars[spec_index];
    parse_options(spec, &options);
    if (options.error_code != 0) {
        return fail_code(error_diagnosis, error_diag_len, options.error_code);
    }
    if (incr <= 0 || start > end) {
        return fail(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT,
                    "stub: invalid bulk job range");
    }
    count = ((long long) end - (long long) start) / incr + 1;
    if (count <= 0 || count > 100000) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    rc = validate_template_submission(jt, error_diagnosis, error_diag_len);
    if (rc != DRMAA_ERRNO_SUCCESS) {
        return rc;
    }

    ids = (char **) calloc((size_t) count, sizeof(char *));
    if (ids == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
    }
    for (i = start; i <= end; i += incr) {
        char job_id[64];
        rc = create_job(jt, &options, job_id, sizeof(job_id),
                        error_diagnosis, error_diag_len);
        if (rc != DRMAA_ERRNO_SUCCESS) {
            free_vector(ids, index);
            return rc;
        }
        ids[index] = dup_string(job_id);
        if (ids[index] == NULL) {
            free_vector(ids, index);
            return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
        }
        index++;
    }

    iter = (drmaa_job_ids_t *) calloc(1, sizeof(*iter));
    if (iter == NULL) {
        free_vector(ids, index);
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
    }
    iter->items = ids;
    iter->count = index;
    iter->pos = 0;
    *jobids = iter;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

/* ------------------------------------------------------------------ */
/* Control and status                                                  */
/* ------------------------------------------------------------------ */

int drmaa_control(const char *job_id, int action,
                  char *error_diagnosis, size_t error_diag_len) {
    size_t i;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (job_id == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    if (action < DRMAA_CONTROL_SUSPEND || action > DRMAA_CONTROL_TERMINATE) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }

    if (strcmp(job_id, DRMAA_JOB_IDS_SESSION_ALL) == 0) {
        int applied = 0;
        for (i = 0; i < g_job_count; i++) {
            if (g_jobs[i].reaped) {
                continue;
            }
            applied++;
            if (action == DRMAA_CONTROL_TERMINATE && !g_jobs[i].done) {
                g_jobs[i].stat = STUB_STAT_ABORTED;
                complete_job(&g_jobs[i]);
            }
        }
        if (applied == 0) {
            return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_JOB);
        }
        copy_out(error_diagnosis, error_diag_len, "");
        return DRMAA_ERRNO_SUCCESS;
    }

    {
        int idx = find_job_index(job_id);
        stub_job_t *job;

        if (idx < 0) {
            return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_JOB);
        }
        job = &g_jobs[idx];
        switch (action) {
            case DRMAA_CONTROL_SUSPEND:
                if (job->state == DRMAA_PS_RUNNING) {
                    job->state = DRMAA_PS_USER_SUSPENDED;
                } else {
                    return fail_code(error_diagnosis, error_diag_len,
                                     DRMAA_ERRNO_SUSPEND_INCONSISTENT_STATE);
                }
                break;
            case DRMAA_CONTROL_RESUME:
                if (job->state == DRMAA_PS_USER_SUSPENDED
                        || job->state == DRMAA_PS_SYSTEM_SUSPENDED
                        || job->state == DRMAA_PS_USER_SYSTEM_SUSPENDED) {
                    job->state = DRMAA_PS_RUNNING;
                } else {
                    return fail_code(error_diagnosis, error_diag_len,
                                     DRMAA_ERRNO_RESUME_INCONSISTENT_STATE);
                }
                break;
            case DRMAA_CONTROL_HOLD:
                if (job->state == DRMAA_PS_RUNNING || job->state == DRMAA_PS_QUEUED_ACTIVE) {
                    job->state = DRMAA_PS_USER_ON_HOLD;
                } else {
                    return fail_code(error_diagnosis, error_diag_len,
                                     DRMAA_ERRNO_HOLD_INCONSISTENT_STATE);
                }
                break;
            case DRMAA_CONTROL_RELEASE:
                if (job->state == DRMAA_PS_USER_ON_HOLD
                        || job->state == DRMAA_PS_SYSTEM_ON_HOLD
                        || job->state == DRMAA_PS_USER_SYSTEM_ON_HOLD) {
                    job->state = DRMAA_PS_QUEUED_ACTIVE;
                } else {
                    return fail_code(error_diagnosis, error_diag_len,
                                     DRMAA_ERRNO_RELEASE_INCONSISTENT_STATE);
                }
                break;
            case DRMAA_CONTROL_TERMINATE:
                if (!job->done) {
                    job->stat = STUB_STAT_ABORTED;
                    complete_job(job);
                }
                break;
            default:
                return fail_code(error_diagnosis, error_diag_len,
                                 DRMAA_ERRNO_INVALID_ARGUMENT);
        }
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_job_ps(const char *job_id, int *remote_ps,
                 char *error_diagnosis, size_t error_diag_len) {
    int idx;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (job_id == NULL || remote_ps == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    idx = find_job_index(job_id);
    if (idx < 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_JOB);
    }
    *remote_ps = g_jobs[idx].state;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

/* ------------------------------------------------------------------ */
/* Synchronize                                                         */
/* ------------------------------------------------------------------ */

int drmaa_synchronize(const char **job_ids, signed long timeout, int dispose,
                      char *error_diagnosis, size_t error_diag_len) {
    size_t i;
    int index;
    int target_count = 0;
    int pending_unfinished = 0;
    unsigned char *targets;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (job_ids == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    targets = (unsigned char *) calloc(g_job_count > 0 ? g_job_count : 1, 1);
    if (targets == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_MEMORY);
    }

    for (index = 0; job_ids[index] != NULL; index++) {
        const char *requested = job_ids[index];
        if (strcmp(requested, DRMAA_JOB_IDS_SESSION_ALL) == 0) {
            for (i = 0; i < g_job_count; i++) {
                if (!g_jobs[i].reaped) {
                    targets[i] = 1;
                }
            }
            continue;
        }
        {
            int idx = find_job_index(requested);
            if (idx < 0) {
                free(targets);
                return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_JOB);
            }
            targets[idx] = 1;
        }
    }

    for (i = 0; i < g_job_count; i++) {
        if (!targets[i]) {
            continue;
        }
        target_count++;
        if (g_jobs[i].pending && !g_jobs[i].done) {
            pending_unfinished++;
        }
    }

    if (target_count > 0 && timeout == 0 && pending_unfinished > 0) {
        free(targets);
        return fail(error_diagnosis, error_diag_len, DRMAA_ERRNO_EXIT_TIMEOUT,
                    "stub: synchronize timed out on pending jobs");
    }

    for (i = 0; i < g_job_count; i++) {
        if (!targets[i]) {
            continue;
        }
        complete_job(&g_jobs[i]);
        if (dispose) {
            g_jobs[i].reaped = 1;
        }
    }
    free(targets);
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

/* ------------------------------------------------------------------ */
/* Wait and w* status helpers                                          */
/* ------------------------------------------------------------------ */

static int make_rusage(drmaa_attr_values_t **rusage) {
    char **items = (char **) calloc(3, sizeof(char *));
    int rc;

    if (items == NULL) {
        return DRMAA_ERRNO_NO_MEMORY;
    }
    items[0] = dup_string("cpu=00:00:01");
    items[1] = dup_string("mem=1024");
    items[2] = dup_string("io=0");
    if (items[0] == NULL || items[1] == NULL || items[2] == NULL) {
        free_vector(items, 3);
        return DRMAA_ERRNO_NO_MEMORY;
    }
    rc = make_values_iterator(items, 3, rusage);
    return rc;
}

int drmaa_wait(const char *job_id, char *job_id_out, size_t job_id_out_len,
               int *stat, signed long timeout, drmaa_attr_values_t **rusage,
               char *error_diagnosis, size_t error_diag_len) {
    int idx;
    stub_job_t *job;
    int rc;

    if (!g_active) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_NO_ACTIVE_SESSION);
    }
    if (job_id == NULL || stat == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    if (strcmp(job_id, DRMAA_JOB_IDS_SESSION_ANY) == 0) {
        idx = find_first_live_job();
    } else {
        idx = find_job_index(job_id);
    }
    if (idx < 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_JOB);
    }
    job = &g_jobs[idx];

    if (job->pending && !job->done && timeout == 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_EXIT_TIMEOUT);
    }

    complete_job(job);
    copy_out(job_id_out, job_id_out_len, job->id);
    *stat = job->stat;
    job->reaped = 1;

    if (job->no_rusage) {
        if (rusage != NULL) {
            *rusage = NULL;
        }
        copy_out(error_diagnosis, error_diag_len, "stub: job has no resource usage");
        return DRMAA_ERRNO_NO_RUSAGE;
    }

    if (rusage != NULL) {
        rc = make_rusage(rusage);
        if (rc != DRMAA_ERRNO_SUCCESS) {
            return fail_code(error_diagnosis, error_diag_len, rc);
        }
    }
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_wifexited(int *exited, int stat,
                    char *error_diagnosis, size_t error_diag_len) {
    if (exited == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    *exited = (stat & STUB_STAT_EXITED) != 0;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_wexitstatus(int *exit_status, int stat,
                      char *error_diagnosis, size_t error_diag_len) {
    if (exit_status == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    *exit_status = (stat >> STUB_STAT_EXIT_SHIFT) & STUB_STAT_EXIT_MASK;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_wifsignaled(int *signaled, int stat,
                      char *error_diagnosis, size_t error_diag_len) {
    if (signaled == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    *signaled = (stat & STUB_STAT_SIGNALED) != 0;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_wtermsig(char *signal, size_t signal_len, int stat,
                   char *error_diagnosis, size_t error_diag_len) {
    int number;
    if (signal == NULL || signal_len == 0) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    number = (stat >> STUB_STAT_SIGNAL_SHIFT) & STUB_STAT_SIGNAL_MASK;
    copy_out(signal, signal_len, signal_name_from_number(number));
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_wcoredump(int *core_dumped, int stat,
                    char *error_diagnosis, size_t error_diag_len) {
    if (core_dumped == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    *core_dumped = (stat & STUB_STAT_CORE) != 0;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}

int drmaa_wifaborted(int *aborted, int stat,
                     char *error_diagnosis, size_t error_diag_len) {
    if (aborted == NULL) {
        return fail_code(error_diagnosis, error_diag_len, DRMAA_ERRNO_INVALID_ARGUMENT);
    }
    *aborted = (stat & STUB_STAT_ABORTED) != 0;
    copy_out(error_diagnosis, error_diag_len, "");
    return DRMAA_ERRNO_SUCCESS;
}
