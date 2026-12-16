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

#include "drmaa_loader.h"

#include <dlfcn.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

#ifdef __APPLE__
static const char *const DEFAULT_LIBRARY_NAMES[] = {
    "libdrmaa.dylib",
    "libdrmaa.so",
    "libdrmaa.so.1",
    "libdrmaa.so.2",
    NULL
};
#else
static const char *const DEFAULT_LIBRARY_NAMES[] = {
    "libdrmaa.so",
    "libdrmaa.so.1",
    "libdrmaa.so.2",
    "libdrmaa.dylib",
    NULL
};
#endif

#define MAX_TRIED_PATHS 64

typedef struct {
    char *paths[MAX_TRIED_PATHS];
    size_t count;
    char *last_error;
} load_state_t;

static size_t append_format(char *buffer, size_t size, size_t offset,
                            const char *format, ...) {
    va_list args;
    int written;

    if (size == 0) {
        return 0;
    }
    if (offset >= size) {
        return size - 1;
    }

    va_start(args, format);
    written = vsnprintf(buffer + offset, size - offset, format, args);
    va_end(args);

    if (written < 0) {
        return offset;
    }
    if ((size_t) written >= size - offset) {
        return size - 1;
    }
    return offset + (size_t) written;
}

static char *duplicate_string(const char *value) {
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

static void record_attempt(load_state_t *state, const char *path) {
    char *copy;
    size_t i;

    for (i = 0; i < state->count; i++) {
        if (strcmp(state->paths[i], path) == 0) {
            return;
        }
    }
    if (state->count >= MAX_TRIED_PATHS) {
        return;
    }
    copy = duplicate_string(path);
    if (copy != NULL) {
        state->paths[state->count++] = copy;
    }
}

static void record_dlerror(load_state_t *state) {
    const char *message = dlerror();
    free(state->last_error);
    state->last_error = duplicate_string(message != NULL ? message : "unknown dlopen error");
}

static int is_directory(const char *path) {
    struct stat info;
    return stat(path, &info) == 0 && S_ISDIR(info.st_mode);
}

static int is_regular_file(const char *path) {
    struct stat info;
    return stat(path, &info) == 0 && S_ISREG(info.st_mode);
}

static char *join_path(const char *directory, const char *name) {
    size_t dir_len = strlen(directory);
    size_t name_len = strlen(name);
    int needs_slash = (dir_len > 0 && directory[dir_len - 1] != '/');
    char *result = (char *) malloc(dir_len + (size_t) needs_slash + name_len + 1);

    if (result == NULL) {
        return NULL;
    }
    memcpy(result, directory, dir_len);
    if (needs_slash) {
        result[dir_len] = '/';
    }
    memcpy(result + dir_len + needs_slash, name, name_len + 1);
    return result;
}

static void resolve_symbols(load_state_t *state, drmaa_api_t *api,
                            const char *library_path) {
#define LOAD_SYMBOL(member, symbol)                                                   \
    do {                                                                              \
        void *address_ = dlsym(api->handle, symbol);                                  \
        if (address_ == NULL) {                                                       \
            record_dlerror(state);                                                    \
            if (state->last_error == NULL) {                                          \
                state->last_error = duplicate_string("missing symbol " symbol);       \
            }                                                                         \
            return;                                                                   \
        }                                                                             \
        memcpy(&api->member, &address_, sizeof(address_));                            \
    } while (0)

    LOAD_SYMBOL(init, "drmaa_init");
    LOAD_SYMBOL(exit_fn, "drmaa_exit");
    LOAD_SYMBOL(allocate_job_template, "drmaa_allocate_job_template");
    LOAD_SYMBOL(delete_job_template, "drmaa_delete_job_template");
    LOAD_SYMBOL(set_attribute, "drmaa_set_attribute");
    LOAD_SYMBOL(get_attribute, "drmaa_get_attribute");
    LOAD_SYMBOL(set_vector_attribute, "drmaa_set_vector_attribute");
    LOAD_SYMBOL(get_vector_attribute, "drmaa_get_vector_attribute");
    LOAD_SYMBOL(get_attribute_names, "drmaa_get_attribute_names");
    LOAD_SYMBOL(get_vector_attribute_names, "drmaa_get_vector_attribute_names");
    LOAD_SYMBOL(get_next_attr_name, "drmaa_get_next_attr_name");
    LOAD_SYMBOL(get_next_attr_value, "drmaa_get_next_attr_value");
    LOAD_SYMBOL(get_next_job_id, "drmaa_get_next_job_id");
    LOAD_SYMBOL(release_attr_names, "drmaa_release_attr_names");
    LOAD_SYMBOL(release_attr_values, "drmaa_release_attr_values");
    LOAD_SYMBOL(release_job_ids, "drmaa_release_job_ids");
    LOAD_SYMBOL(run_job, "drmaa_run_job");
    LOAD_SYMBOL(run_bulk_jobs, "drmaa_run_bulk_jobs");
    LOAD_SYMBOL(control, "drmaa_control");
    LOAD_SYMBOL(job_ps, "drmaa_job_ps");
    LOAD_SYMBOL(synchronize, "drmaa_synchronize");
    LOAD_SYMBOL(wait, "drmaa_wait");
    LOAD_SYMBOL(wifexited, "drmaa_wifexited");
    LOAD_SYMBOL(wexitstatus, "drmaa_wexitstatus");
    LOAD_SYMBOL(wifsignaled, "drmaa_wifsignaled");
    LOAD_SYMBOL(wtermsig, "drmaa_wtermsig");
    LOAD_SYMBOL(wcoredump, "drmaa_wcoredump");
    LOAD_SYMBOL(wifaborted, "drmaa_wifaborted");
    LOAD_SYMBOL(strerror_fn, "drmaa_strerror");
    LOAD_SYMBOL(get_contact, "drmaa_get_contact");
    LOAD_SYMBOL(version, "drmaa_version");
    LOAD_SYMBOL(get_DRM_system, "drmaa_get_DRM_system");
    LOAD_SYMBOL(get_DRMAA_implementation, "drmaa_get_DRMAA_implementation");

#undef LOAD_SYMBOL

    (void) library_path;
}

static int try_library(load_state_t *state, drmaa_api_t *api, const char *path) {
    char resolved[4096];
    const char *attempt_path = path;
    void *handle;

    record_attempt(state, path);

    /*
     * dlopen("libfoo.so") searches the linker path, not the current
     * directory.  If a plain relative filename is an existing file, load it
     * as "./filename".
     */
    if (strchr(path, '/') == NULL && is_regular_file(path)) {
        if (snprintf(resolved, sizeof(resolved), "./%s", path) < (int) sizeof(resolved)) {
            attempt_path = resolved;
        }
    }

    free(state->last_error);
    state->last_error = NULL;
    dlerror();
    /*
     * RTLD_GLOBAL puts the backend and its dependencies in the process-wide
     * symbol scope.  Plugins that the backend loads later need these
     * symbols: Slurm's auth_munge.so resolves slurm_conf from Slurm's
     * libslurm/libslurmfull libraries, for example.  With RTLD_LOCAL those
     * symbols stay private and plugin loading fails with
     * "undefined symbol: slurm_conf".
     */
    handle = dlopen(attempt_path, RTLD_NOW | RTLD_GLOBAL);
    if (handle == NULL) {
        record_dlerror(state);
        return -1;
    }

    free(state->last_error);
    state->last_error = NULL;
    api->handle = handle;
    resolve_symbols(state, api, attempt_path);
    if (state->last_error != NULL) {
        dlclose(handle);
        memset(api, 0, sizeof(*api));
        return -1;
    }
    return 0;
}

static int try_directory(load_state_t *state, drmaa_api_t *api, const char *directory) {
    size_t i;

    for (i = 0; DEFAULT_LIBRARY_NAMES[i] != NULL; i++) {
        char *path = join_path(directory, DEFAULT_LIBRARY_NAMES[i]);
        int result;

        if (path == NULL) {
            free(state->last_error);
            state->last_error = duplicate_string("out of memory while building library path");
            return -1;
        }
        result = try_library(state, api, path);
        free(path);
        if (result == 0) {
            return 0;
        }
    }
    return -1;
}

static int try_entry(load_state_t *state, drmaa_api_t *api, const char *entry) {
    if (is_directory(entry)) {
        return try_directory(state, api, entry);
    }
    return try_library(state, api, entry);
}

static void build_error(load_state_t *state, const char *explicit_path,
                        char *error, size_t error_len) {
    size_t offset = 0;
    size_t i;

    offset = append_format(error, error_len, offset,
            "Could not load the DRMAA C library (libdrmaa).\n");
    if (explicit_path != NULL && explicit_path[0] != '\0') {
        offset = append_format(error, error_len, offset,
                "Configured path: %s\n", explicit_path);
    }
    offset = append_format(error, error_len, offset,
            "Set -Ddrmaa.library=/full/path/libdrmaa.so or DRMAA_LIBRARY_PATH "
            "to a slurm-drmaa or SGE libdrmaa library or its directory.\n");
    offset = append_format(error, error_len, offset, "Tried:\n");
    for (i = 0; i < state->count; i++) {
        offset = append_format(error, error_len, offset, "  - %s\n", state->paths[i]);
    }
    if (state->last_error != NULL) {
        offset = append_format(error, error_len, offset,
                "Last dynamic loader error: %s\n", state->last_error);
    }
    (void) offset;
}

int drmaa_load_library(const char *explicit_path, drmaa_api_t *api,
                       char *error, size_t error_len) {
    load_state_t state;
    size_t i;
    int loaded = -1;

    memset(&state, 0, sizeof(state));
    memset(api, 0, sizeof(*api));
    if (error != NULL && error_len > 0) {
        error[0] = '\0';
    }

    if (explicit_path != NULL && explicit_path[0] != '\0') {
        char *copy = duplicate_string(explicit_path);
        char *save = NULL;
        char *entry;

        if (copy == NULL) {
            if (error != NULL && error_len > 0) {
                snprintf(error, error_len, "Out of memory while reading the DRMAA library path.");
            }
            return -1;
        }

        for (entry = strtok_r(copy, ":", &save); entry != NULL;
                entry = strtok_r(NULL, ":", &save)) {
            if (entry[0] == '\0') {
                continue;
            }
            if (try_entry(&state, api, entry) == 0) {
                loaded = 0;
                break;
            }
        }
        free(copy);
    } else {
        for (i = 0; DEFAULT_LIBRARY_NAMES[i] != NULL; i++) {
            if (try_library(&state, api, DEFAULT_LIBRARY_NAMES[i]) == 0) {
                loaded = 0;
                break;
            }
        }
    }

    if (loaded != 0) {
        build_error(&state, explicit_path, error, error_len);
    }

    for (i = 0; i < state.count; i++) {
        free(state.paths[i]);
    }
    free(state.last_error);
    return loaded;
}

void drmaa_unload_library(drmaa_api_t *api) {
    if (api != NULL && api->handle != NULL) {
        dlclose(api->handle);
    }
    if (api != NULL) {
        memset(api, 0, sizeof(*api));
    }
}
