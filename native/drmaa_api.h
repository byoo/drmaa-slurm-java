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
 * Minimal self-contained declarations for the OGF DRMAA version 1 C API.
 *
 * The names, constants and signatures follow the DRMAA 1.0 C binding
 * (GFD.133 / GFD.22).  The JNI bridge resolves these symbols at runtime from
 * slurm-drmaa's libdrmaa or from SGE's libdrmaa, so no scheduler headers are
 * needed to compile it.
 */

#ifndef DRMAA_SLURM_JAVA_DRMAA_API_H
#define DRMAA_SLURM_JAVA_DRMAA_API_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct drmaa_job_template_s drmaa_job_template_t;
typedef struct drmaa_attr_names_s drmaa_attr_names_t;
typedef struct drmaa_attr_values_s drmaa_attr_values_t;
typedef struct drmaa_job_ids_s drmaa_job_ids_t;

#define DRMAA_ATTR_BUFFER          1024
#define DRMAA_CONTACT_BUFFER       1024
#define DRMAA_DRM_SYSTEM_BUFFER    1024
#define DRMAA_DRMAA_IMPL_BUFFER    1024
#define DRMAA_ERROR_STRING_BUFFER  4096
#define DRMAA_JOBNAME_BUFFER       128
#define DRMAA_SIGNAL_BUFFER        32

#define DRMAA_TIMEOUT_NO_WAIT       0
#define DRMAA_TIMEOUT_WAIT_FOREVER  (-1)

#define DRMAA_PS_UNDETERMINED          0x00
#define DRMAA_PS_QUEUED_ACTIVE         0x10
#define DRMAA_PS_SYSTEM_ON_HOLD        0x11
#define DRMAA_PS_USER_ON_HOLD          0x12
#define DRMAA_PS_USER_SYSTEM_ON_HOLD   0x13
#define DRMAA_PS_RUNNING               0x20
#define DRMAA_PS_SYSTEM_SUSPENDED      0x21
#define DRMAA_PS_USER_SUSPENDED        0x22
#define DRMAA_PS_USER_SYSTEM_SUSPENDED 0x23
#define DRMAA_PS_DONE                  0x30
#define DRMAA_PS_FAILED                0x40

#define DRMAA_CONTROL_SUSPEND   0
#define DRMAA_CONTROL_RESUME    1
#define DRMAA_CONTROL_HOLD      2
#define DRMAA_CONTROL_RELEASE   3
#define DRMAA_CONTROL_TERMINATE 4

#define DRMAA_JOB_IDS_SESSION_ALL "DRMAA_JOB_IDS_SESSION_ALL"
#define DRMAA_JOB_IDS_SESSION_ANY "DRMAA_JOB_IDS_SESSION_ANY"

#define DRMAA_SUBMISSION_STATE_ACTIVE "drmaa_active"
#define DRMAA_SUBMISSION_STATE_HOLD   "drmaa_hold"

#define DRMAA_ERRNO_SUCCESS                              0
#define DRMAA_ERRNO_INTERNAL_ERROR                       1
#define DRMAA_ERRNO_DRM_COMMUNICATION_FAILURE            2
#define DRMAA_ERRNO_AUTH_FAILURE                         3
#define DRMAA_ERRNO_INVALID_ARGUMENT                     4
#define DRMAA_ERRNO_NO_ACTIVE_SESSION                    5
#define DRMAA_ERRNO_NO_MEMORY                            6
#define DRMAA_ERRNO_INVALID_CONTACT_STRING               7
#define DRMAA_ERRNO_DEFAULT_CONTACT_STRING_ERROR         8
#define DRMAA_ERRNO_NO_DEFAULT_CONTACT_STRING_SELECTED   9
#define DRMAA_ERRNO_DRMS_INIT_FAILED                     10
#define DRMAA_ERRNO_ALREADY_ACTIVE_SESSION               11
#define DRMAA_ERRNO_DRMS_EXIT_ERROR                      12
#define DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT             13
#define DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE              14
#define DRMAA_ERRNO_CONFLICTING_ATTRIBUTE_VALUES         15
#define DRMAA_ERRNO_TRY_LATER                            16
#define DRMAA_ERRNO_DENIED_BY_DRM                        17
#define DRMAA_ERRNO_INVALID_JOB                          18
#define DRMAA_ERRNO_RESUME_INCONSISTENT_STATE            19
#define DRMAA_ERRNO_SUSPEND_INCONSISTENT_STATE           20
#define DRMAA_ERRNO_HOLD_INCONSISTENT_STATE              21
#define DRMAA_ERRNO_RELEASE_INCONSISTENT_STATE           22
#define DRMAA_ERRNO_EXIT_TIMEOUT                         23
#define DRMAA_ERRNO_NO_RUSAGE                            24
#define DRMAA_ERRNO_NO_MORE_ELEMENTS                     25

int drmaa_init(const char *contact, char *error_diagnosis, size_t error_diag_len);
int drmaa_exit(char *error_diagnosis, size_t error_diag_len);

int drmaa_allocate_job_template(drmaa_job_template_t **jt,
                                char *error_diagnosis, size_t error_diag_len);
int drmaa_delete_job_template(drmaa_job_template_t *jt,
                              char *error_diagnosis, size_t error_diag_len);
int drmaa_set_attribute(drmaa_job_template_t *jt, const char *name, const char *value,
                        char *error_diagnosis, size_t error_diag_len);
int drmaa_get_attribute(drmaa_job_template_t *jt, const char *name,
                        char *value, size_t value_len,
                        char *error_diagnosis, size_t error_diag_len);
int drmaa_set_vector_attribute(drmaa_job_template_t *jt, const char *name,
                               const char *value[],
                               char *error_diagnosis, size_t error_diag_len);
int drmaa_get_vector_attribute(drmaa_job_template_t *jt, const char *name,
                               drmaa_attr_values_t **values,
                               char *error_diagnosis, size_t error_diag_len);
int drmaa_get_attribute_names(drmaa_attr_names_t **values,
                              char *error_diagnosis, size_t error_diag_len);
int drmaa_get_vector_attribute_names(drmaa_attr_names_t **values,
                                     char *error_diagnosis, size_t error_diag_len);

int drmaa_get_next_attr_name(drmaa_attr_names_t *values, char *value, size_t value_len);
int drmaa_get_next_attr_value(drmaa_attr_values_t *values, char *value, size_t value_len);
int drmaa_get_next_job_id(drmaa_job_ids_t *values, char *value, size_t value_len);
void drmaa_release_attr_names(drmaa_attr_names_t *values);
void drmaa_release_attr_values(drmaa_attr_values_t *values);
void drmaa_release_job_ids(drmaa_job_ids_t *values);

int drmaa_run_job(char *job_id, size_t job_id_len, const drmaa_job_template_t *jt,
                  char *error_diagnosis, size_t error_diag_len);
int drmaa_run_bulk_jobs(drmaa_job_ids_t **jobids, const drmaa_job_template_t *jt,
                        int start, int end, int incr,
                        char *error_diagnosis, size_t error_diag_len);
int drmaa_control(const char *job_id, int action,
                  char *error_diagnosis, size_t error_diag_len);
int drmaa_job_ps(const char *job_id, int *remote_ps,
                 char *error_diagnosis, size_t error_diag_len);
int drmaa_synchronize(const char **job_ids, signed long timeout, int dispose,
                      char *error_diagnosis, size_t error_diag_len);
int drmaa_wait(const char *job_id, char *job_id_out, size_t job_id_out_len,
               int *stat, signed long timeout, drmaa_attr_values_t **rusage,
               char *error_diagnosis, size_t error_diag_len);

int drmaa_wifexited(int *exited, int stat,
                    char *error_diagnosis, size_t error_diag_len);
int drmaa_wexitstatus(int *exit_status, int stat,
                      char *error_diagnosis, size_t error_diag_len);
int drmaa_wifsignaled(int *signaled, int stat,
                      char *error_diagnosis, size_t error_diag_len);
int drmaa_wtermsig(char *signal, size_t signal_len, int stat,
                   char *error_diagnosis, size_t error_diag_len);
int drmaa_wcoredump(int *core_dumped, int stat,
                    char *error_diagnosis, size_t error_diag_len);
int drmaa_wifaborted(int *aborted, int stat,
                     char *error_diagnosis, size_t error_diag_len);

const char *drmaa_strerror(int drmaa_errno);
int drmaa_get_contact(char *contact, size_t contact_len,
                      char *error_diagnosis, size_t error_diag_len);
int drmaa_version(unsigned int *major, unsigned int *minor,
                  char *error_diagnosis, size_t error_diag_len);
int drmaa_get_DRM_system(char *drm_system, size_t drm_system_len,
                         char *error_diagnosis, size_t error_diag_len);
int drmaa_get_DRMAA_implementation(char *drmaa_impl, size_t drmaa_impl_len,
                                   char *error_diagnosis, size_t error_diag_len);

#ifdef __cplusplus
}
#endif

#endif /* DRMAA_SLURM_JAVA_DRMAA_API_H */
