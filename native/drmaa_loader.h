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

#ifndef DRMAA_SLURM_JAVA_DRMAA_LOADER_H
#define DRMAA_SLURM_JAVA_DRMAA_LOADER_H

#include <stddef.h>
#include "drmaa_api.h"

/*
 * Function table filled by drmaa_load_library().
 *
 * drmaa_get_num_* is intentionally not used: SGE declares its result as
 * int *, while slurm-drmaa/drmaa-utils declares size_t *.  Iterating with
 * drmaa_get_next_* avoids that ABI difference.
 */
typedef struct drmaa_api_s {
    void *handle;

    int (*init)(const char *, char *, size_t);
    int (*exit_fn)(char *, size_t);

    int (*allocate_job_template)(drmaa_job_template_t **, char *, size_t);
    int (*delete_job_template)(drmaa_job_template_t *, char *, size_t);
    int (*set_attribute)(drmaa_job_template_t *, const char *, const char *, char *, size_t);
    int (*get_attribute)(drmaa_job_template_t *, const char *, char *, size_t, char *, size_t);
    int (*set_vector_attribute)(drmaa_job_template_t *, const char *, const char *[], char *, size_t);
    int (*get_vector_attribute)(drmaa_job_template_t *, const char *, drmaa_attr_values_t **, char *, size_t);
    int (*get_attribute_names)(drmaa_attr_names_t **, char *, size_t);
    int (*get_vector_attribute_names)(drmaa_attr_names_t **, char *, size_t);

    int (*get_next_attr_name)(drmaa_attr_names_t *, char *, size_t);
    int (*get_next_attr_value)(drmaa_attr_values_t *, char *, size_t);
    int (*get_next_job_id)(drmaa_job_ids_t *, char *, size_t);
    void (*release_attr_names)(drmaa_attr_names_t *);
    void (*release_attr_values)(drmaa_attr_values_t *);
    void (*release_job_ids)(drmaa_job_ids_t *);

    int (*run_job)(char *, size_t, const drmaa_job_template_t *, char *, size_t);
    int (*run_bulk_jobs)(drmaa_job_ids_t **, const drmaa_job_template_t *, int, int, int, char *, size_t);
    int (*control)(const char *, int, char *, size_t);
    int (*job_ps)(const char *, int *, char *, size_t);
    int (*synchronize)(const char **, signed long, int, char *, size_t);
    int (*wait)(const char *, char *, size_t, int *, signed long, drmaa_attr_values_t **, char *, size_t);

    int (*wifexited)(int *, int, char *, size_t);
    int (*wexitstatus)(int *, int, char *, size_t);
    int (*wifsignaled)(int *, int, char *, size_t);
    int (*wtermsig)(char *, size_t, int, char *, size_t);
    int (*wcoredump)(int *, int, char *, size_t);
    int (*wifaborted)(int *, int, char *, size_t);

    const char *(*strerror_fn)(int);
    int (*get_contact)(char *, size_t, char *, size_t);
    int (*version)(unsigned int *, unsigned int *, char *, size_t);
    int (*get_DRM_system)(char *, size_t, char *, size_t);
    int (*get_DRMAA_implementation)(char *, size_t, char *, size_t);
} drmaa_api_t;

/*
 * Loads the DRMAA C library and resolves every symbol.
 *
 * explicit_path may be NULL.  When set, it is a colon-separated list of
 * library files or directories.  When NULL, the library is searched through
 * the platform's dynamic linker search path.
 *
 * The library is opened with RTLD_GLOBAL so its dependencies are visible to
 * scheduler plugins loaded later by the backend (for example Slurm's
 * auth_munge.so, which needs slurm_conf from Slurm's libslurm/libslurmfull
 * libraries).
 *
 * Returns 0 on success.  On failure returns -1 and writes a multi-line,
 * NUL-terminated diagnostic to error.
 */
int drmaa_load_library(const char *explicit_path, drmaa_api_t *api,
                       char *error, size_t error_len);

/* Closes a handle previously loaded into api. */
void drmaa_unload_library(drmaa_api_t *api);

#endif /* DRMAA_SLURM_JAVA_DRMAA_LOADER_H */
