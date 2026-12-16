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
 * Test plugin loaded by the stub backend when DRMAA_STUB_TEST_PLUGIN names
 * this library.  It is not linked against the stub, like Slurm's plugins it
 * relies on the stub (and its dependencies) being in the global symbol scope.
 * The loader test therefore fails if the DRMAA backend is opened RTLD_LOCAL.
 */

extern int drmaa_stub_global_probe_symbol(void);

int drmaa_stub_plugin_probe(void) {
    return drmaa_stub_global_probe_symbol() == 4242 ? 1 : 0;
}
