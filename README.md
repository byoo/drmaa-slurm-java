# drmaa-slurm-java

A Java DRMAA version 1 binding for Slurm, using
[slurm-drmaa](https://github.com/natefoo/slurm-drmaa) as the C backend.
The Java API and service-provider layout follow
[hpc-gridware/drmaa-java](https://github.com/hpc-gridware/drmaa-java), so
existing SGE DRMAA Java programs can replace `drmaa.jar` with this jar without
source changes.

The jar contains:

* the standard `org.ggf.drmaa` Java API, copied unmodified from
  `hpc-gridware/drmaa-java`;
* the drop-in implementation package `com.sun.grid.drmaa`
  (`SessionFactoryImpl`, `SessionImpl`, `JobTemplateImpl`, `JobInfoImpl`);
* the `META-INF/services/org.ggf.drmaa.SessionFactory` service registration.

The JNI bridge in `libdrmaa_jni` has **no link-time dependency** on a
scheduler. It loads a standard DRMAA C library at runtime, so the same jar can
use slurm-drmaa's `libdrmaa` or SGE/Open Cluster Scheduler's `libdrmaa`.

## Layout

```
pom.xml                         Maven build (compiles Java, runs make, runs JUnit 5)
Makefile                        Builds libdrmaa_jni and the test stub
License_SISSL_v1-2.txt          License of the copied org.ggf.drmaa API files
License_APACHE_v2-0.txt         License of the new code
src/main/java/org/ggf/drmaa/    Standard DRMAA Java API (unmodified)
src/main/java/com/sun/grid/drmaa/
                                SessionFactoryImpl, SessionImpl,
                                JobTemplateImpl, JobInfoImpl
src/main/resources/META-INF/services/org.ggf.drmaa.SessionFactory
native/drmaa_api.h              Self-contained declarations of the DRMAA C API
native/drmaa_loader.[ch]        Runtime dlopen/dlsym loader and symbol table
native/drmaa_jni.c              JNI bridge, error mapping, template table
native/test/stub_drmaa.c        In-memory DRMAA C backend used by the tests
native/test/stub_global_plugin.c
                                Test plugin that needs a global stub symbol
src/test/java/com/sun/grid/drmaa/
                                JUnit 5 tests, including loader subprocess tests
examples/SlurmVerify.java       Real-cluster verification example (paths,
                                job control, e-mail behavior)
.github/workflows/ci.yml        GitHub Actions CI (Linux, JDK 8 and 17)
```

## Requirements

* JDK 8 or newer with JNI headers (`$JAVA_HOME/include` and
  `$JAVA_HOME/include/{linux,darwin}`). When Maven runs on JDK 8, `java.home`
  points to `<jdk>/jre`; the Makefile then finds the headers in the parent
  `<jdk>/include` directory.
* A C99 compiler, `make`, and Maven 3.6 or newer.
* A DRMAA C library at runtime:
  * [slurm-drmaa](https://github.com/natefoo/slurm-drmaa), built against the
    Slurm version installed on the cluster, or
  * SGE / Open Cluster Scheduler `libdrmaa`.
* On Linux, the JNI library also needs `libdl` and `pthread` (provided by glibc).

## Build

```sh
mvn test       # builds native libraries, compiles Java, runs the 50 tests
mvn package    # also creates target/drmaa-slurm-java-1.0.0.jar
```

Maven runs `make jni stub plugin` in `generate-resources` and writes native
outputs to `target/native/`:

* `libdrmaa_jni.so` (Linux) or `libdrmaa_jni.dylib` (macOS)
* `libdrmaa_stub.so` / `libdrmaa_stub.dylib` (test backend only)
* `libdrmaa_stub_plugin.so` / `libdrmaa_stub_plugin.dylib` (test plugin only)

To build only the Java jar on a machine without a C compiler or `make`:

```sh
mvn -DskipNative package
```

`-DskipNative` deactivates the native build and also skips the tests, because
the tests need the compiled stub backend.

GitHub Actions runs `mvn -B clean package` and compiles
`examples/SlurmVerify.java` on Linux with JDK 8 and JDK 17 for every push to
`main` and every pull request; see `.github/workflows/ci.yml`.

To build the native libraries directly:

```sh
make JAVA_HOME=/path/to/jdk jni stub plugin
```

The JNI library is **not** embedded in the jar. Install it next to the
application or add `target/native` to `java.library.path` in a test setup.

## Runtime configuration

Two libraries are loaded, each with its own setting.

### 1. JNI bridge library

`com.sun.grid.drmaa.SessionImpl` loads the JNI bridge when the class is first
initialized. In order of precedence:

1. `-Ddrmaa.jni.library=/full/path/libdrmaa_jni.so` (or `.dylib`)
2. Environment variable `DRMAA_JNI_LIBRARY=/full/path/libdrmaa_jni.so`
3. `System.loadLibrary("drmaa_jni")`: searches `-Djava.library.path` and the
   platform loader path (`LD_LIBRARY_PATH`, `DYLD_LIBRARY_PATH`)

A clear `UnsatisfiedLinkError` is thrown if the JNI library cannot be loaded.

### 2. DRMAA C backend (`libdrmaa`)

On the first native call, `libdrmaa_jni` loads the DRMAA C library. In order of
precedence:

1. `-Ddrmaa.library=...` (read once by the JNI library on first use)
2. Environment variable `DRMAA_LIBRARY_PATH=...`
3. Default names searched by the platform dynamic linker:
   `libdrmaa.so`, `libdrmaa.so.1`, `libdrmaa.so.2`, `libdrmaa.dylib`

The value of `-Ddrmaa.library` or `DRMAA_LIBRARY_PATH` is a colon-separated
list. Each entry can be:

* a path to a library file, or
* a directory. A directory is searched for the default names above
  (`libdrmaa.so`, `libdrmaa.so.1`, `libdrmaa.so.2`, `libdrmaa.dylib`).

Example:

```sh
java \
  -Djava.library.path=/opt/drmaa-slurm/lib \
  -Ddrmaa.library=/opt/slurm-drmaa/lib/libdrmaa.so \
  -cp drmaa-slurm-java-1.0.0.jar:myapp.jar myapp.Main
```

If loading fails, the `UnsatisfiedLinkError` message lists the configured
path, every path that was tried, the last `dlopen` error, and the names of the
configuration properties/environment variables.

The loader resolves all DRMAA C symbols with `dlsym`. If any required symbol is
missing, loading fails with a diagnostic.

The loader opens `libdrmaa` with `RTLD_NOW | RTLD_GLOBAL`. Scheduler plugins
that the backend loads later need the backend's dependency symbols in the
process-wide symbol scope. On Slurm, `auth_munge.so` needs `slurm_conf` from
Slurm's libraries (`libslurm`/`libslurmfull`). With `RTLD_LOCAL`, Slurm stops
with
`plugin_load_from_file: dlopen(.../auth_munge.so): ... undefined symbol: slurm_conf`.

## Usage

The API is the standard `org.ggf.drmaa` API. The service loader finds
`com.sun.grid.drmaa.SessionFactoryImpl` from the jar's
`META-INF/services/org.ggf.drmaa.SessionFactory` file.

```java
import java.util.Arrays;
import org.ggf.drmaa.JobInfo;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SessionFactory;

public class Example {
    public static void main(String[] args) throws Exception {
        SessionFactory factory = SessionFactory.getFactory();
        Session session = factory.getSession();

        session.init(null);
        try {
            JobTemplate jt = session.createJobTemplate();
            jt.setRemoteCommand("/bin/echo");
            jt.setArgs(Arrays.asList("Hello", "from DRMAA"));
            jt.setJobName("drmaa_example");
            // slurm-drmaa wants a host:path string; an empty host means local.
            jt.setOutputPath(":/tmp/drmaa_example.out");
            jt.setJoinFiles(true);

            String jobId = session.runJob(jt);
            session.deleteJobTemplate(jt);

            JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
            if (info.wasAborted()) {
                System.out.println("Job " + info.getJobId() + " never ran");
            } else if (info.hasSignaled()) {
                System.out.println("Job terminated by signal "
                        + info.getTerminatingSignal());
            } else if (info.hasExited()) {
                System.out.println("Exit status: " + info.getExitStatus());
            }
            if (info.getResourceUsage() != null) {
                System.out.println("Resource usage: " + info.getResourceUsage());
            }
        } finally {
            session.exit();
        }
    }
}
```

Compile and run against the built jar:

```sh
javac -cp target/drmaa-slurm-java-1.0.0.jar Example.java
java -Djava.library.path=target/native \
     -Ddrmaa.library=/path/to/libdrmaa.so \
     -cp .:target/drmaa-slurm-java-1.0.0.jar Example
```

Use the classpath separator for your platform (`:` on Linux and macOS).
Replace `libdrmaa.so` with `libdrmaa.dylib` if testing a macOS build of a DRMAA
C library.

## Verification against a real Slurm cluster

`examples/SlurmVerify.java` is a small self-checking example that uses only
the public `org.ggf.drmaa` API. One run performs three groups of checks:

* file paths: a job that reads `input.txt` and writes stdout and stderr to
  separate `:path` files, a job with `joinFiles(true)`, and a path without a
  colon that must be rejected with `InvalidAttributeFormatException`;
* job control: submit `/bin/sleep 300` with `HOLD_STATE`, check
  `USER_ON_HOLD`/`SYSTEM_ON_HOLD`, call `control(RELEASE)`, check `RUNNING` or
  `QUEUED_ACTIVE`, call `control(TERMINATE)`, and wait for the job to end;
* e-mail: two held `/bin/sleep 300` jobs checked with
  `scontrol show job <id>`: `setBlockEmail(false)` must show
  `MailUser=<address>` and `MailType` with BEGIN, END, and FAIL;
  `setBlockEmail(true)` must omit the `MailUser`/`MailType` line. The example
  terminates both held jobs.

All input and output files go to `--workdir`. This directory must be on a
filesystem shared by the submit host and all compute nodes (for example your
home directory or a project directory on NFS/Lustre/GPFS). Do not use a
login-node-only `/tmp`.

### 1. Find libdrmaa and check Slurm

On the submit host (login node):

```sh
scontrol ping
scontrol show config | grep -E '^(ClusterName|SchedulerType|MailProg)'
ldconfig -p 2>/dev/null | grep -i drmaa
find /usr /usr/local /opt -name 'libdrmaa.so*' 2>/dev/null
```

Set `LIBDRMAA` to the full path of the slurm-drmaa `libdrmaa.so` and check that
its Slurm libraries resolve:

```sh
LIBDRMAA=/path/to/slurm-drmaa/lib/libdrmaa.so
ldd "$LIBDRMAA" | grep 'not found' || echo "all libdrmaa dependencies found"
```

If `ldd` reports missing Slurm libraries, add their directory to
`LD_LIBRARY_PATH` before running Java:

```sh
export LD_LIBRARY_PATH=/path/to/slurm/lib:${LD_LIBRARY_PATH:-}
```

If the example stops with `auth_munge.so: ... undefined symbol: slurm_conf`
(or another undefined Slurm symbol), first make sure `libdrmaa_jni.so` is
built from the current source and is the library that Java loads. The loader
in older builds used `RTLD_LOCAL` and kept the Slurm libraries out of the
global symbol scope. If the error remains after you rebuild and redeploy the
JNI bridge, compare the Slurm libraries used by `libdrmaa` and `scontrol`:

```sh
ldd "$LIBDRMAA" | grep -E 'libslurm'
ldd "$(command -v scontrol)" | grep -E 'libslurm'
```

Both commands must show shared Slurm libraries from the same Slurm version
and installation (for example `/usr/lib64/libslurm.so.38` and
`/usr/lib64/libslurmfull.so.38`). If `libdrmaa` shows no `libslurm` line, it
may link Slurm statically; rebuild slurm-drmaa against the shared Slurm
libraries. If the versions differ, rebuild slurm-drmaa with the headers and
libraries of the Slurm installation that provides `scontrol` and the plugins.

### 2. Build the jar and compile the example

Run this on a Linux host with JDK 8+, Maven, `make`, and a C compiler:

```sh
cd /path/to/drmaa-slurm-java
export JAVA_HOME=/path/to/jdk
export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -DskipTests package
mkdir -p target/example-classes
javac -cp target/drmaa-slurm-java-1.0.0.jar \
      -d target/example-classes examples/SlurmVerify.java
```

On Linux the build creates `target/native/libdrmaa_jni.so` and
`target/drmaa-slurm-java-1.0.0.jar`.

### 3. Run all checks

Set the variables once, then run the example:

```sh
cd /path/to/drmaa-slurm-java
export JAVA_HOME=/path/to/jdk
export PATH="$JAVA_HOME/bin:$PATH"
export LIBDRMAA=/path/to/slurm-drmaa/lib/libdrmaa.so
export WORKDIR="$HOME/drmaa-verify"
export EMAIL="you@example.com"     # use your real e-mail address
mkdir -p "$WORKDIR"

java -Djava.library.path=target/native \
     -Ddrmaa.library="$LIBDRMAA" \
     -cp "target/drmaa-slurm-java-1.0.0.jar:target/example-classes" \
     SlurmVerify --workdir "$WORKDIR" --email "$EMAIL"
```

The run starts with the loaded backend and ends with the summary. With
slurm-drmaa the first lines look like:

```text
DRMAA implementation: DRMAA for Slurm <version>
DRM system: SLURM <version>
Work directory: /home/you/drmaa-verify
```

The run must end with:

```text
Summary: 6 passed, 0 failed
```

and exit with status 0. A failure prints `FAIL  <check>: <reason>` and exits
with status 1. `scontrol` must be on `PATH`.

If a job times out, the failure message includes `JobState`, `Reason`,
`Partition`, and `Account` from `scontrol show job`. If the job was pending,
select a partition or account with the optional native specification
(slurm-drmaa option syntax):

```sh
java -Djava.library.path=target/native \
     -Ddrmaa.library="$LIBDRMAA" \
     -cp "target/drmaa-slurm-java-1.0.0.jar:target/example-classes" \
     SlurmVerify --workdir "$WORKDIR" --email "$EMAIL" \
     --native-spec "--partition=debug --account=myacct"
```

### 4. What the checks verify

**File paths**. Files written in `$WORKDIR`: `input.txt`, `paths.out`,
`paths.err`, `joined.out`.

* Separate files: `paths.out` contains `DRMAA_STDOUT_MARKER` and the two lines
  from `input.txt`; `paths.err` contains `DRMAA_STDERR_MARKER`; neither file
  contains the other stream's marker; exit status is 0.
* Joined files: `joinFiles(true)` with only `outputPath` set writes both
  `DRMAA_STDOUT_MARKER` and `DRMAA_STDERR_MARKER` to `joined.out`.
* Colon requirement: `setOutputPath("missing-colon.out")` must make `runJob`
  throw `InvalidAttributeFormatException`.

Inspect the files manually after a run:

```sh
ls -l "$WORKDIR"
cat "$WORKDIR/paths.out" "$WORKDIR/paths.err" "$WORKDIR/joined.out"
```

**Job control**. The example prints the job ID and the DRMAA status at each
step. The expected sequence is:

```text
status while held: USER_ON_HOLD          (or SYSTEM_ON_HOLD)
status after RELEASE: RUNNING            (or QUEUED_ACTIVE on a busy queue)
terminated job
```

After `TERMINATE`, `wait` must return a `JobInfo`; a successful return means
the job ended. The example accepts any returned termination status because
slurm-drmaa can report exit status 0 when a still-pending job is cancelled.
`SUSPEND`/`RESUME` are not tested: slurm-drmaa calls
`slurm_suspend`/`slurm_resume`, which need Slurm suspend configuration and
normally privileges a regular user does not have.

**E-mail**. `scontrol show job <id>` prints `MailUser` and `MailType`
when both are set; slurm-drmaa sets `mail_type` to BEGIN, END, and FAIL for one
address. Expected results:

* `setBlockEmail(false)`: `MailUser=<your address>` appears in the held job's
  `scontrol show job` output, and `MailType` includes `BEGIN`, `END`, and
  `FAIL`.
* `setBlockEmail(true)`: neither `MailUser` nor `MailType` appears. The bridge
  withholds the address vector from slurm-drmaa while e-mail is blocked, so
  slurm-drmaa does not set `mail_type`. If this check fails and the backend
  is a custom slurm-drmaa build, retry with
  `-Ddrmaa.block_email.workaround=true`.

These checks inspect the Slurm job record only; they do not test delivery to
your mailbox. Delivery depends on slurmctld's `MailProg` and your MTA, and the
allowed-email job can send a Slurm notification when the example terminates it.

### 5. Clean up

The example terminates its jobs on success and on checked failures. If it is
interrupted (Ctrl-C), cancel any printed job ID and check for leftovers:

```sh
squeue -u "$USER" -o "%.18i %.9P %.24j %.8T %.10M %.20R"
scancel <job-id>
```

To remove the example files after inspection: `rm -rf "$WORKDIR"`.

## Behavior notes

### Attribute handling across backends

SGE and slurm-drmaa report unset template attributes differently:

* SGE returns `DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE` for unset attributes.
* slurm-drmaa returns `""` for unset scalar attributes and an empty iterator
  for unset vector attributes.

`JobTemplateImpl` keeps a Java-side mirror of attributes that were set
successfully. Getters still call the native DRMAA getter first, so a deleted
template, an inactive session, or an unsupported attribute is reported
consistently. For supported attributes, getters then return Java values:
`null` for unset strings/lists/maps/sets, `false` for unset booleans, `0` for an
unset time limit, and `ACTIVE_STATE` for an unset submission state.

Unsupported attributes throw `UnsupportedAttributeException` on both set and
get. Supported attributes are discovered from
`drmaa_get_attribute_names()` / `drmaa_get_vector_attribute_names()` on each
call, so support is determined by the loaded backend.

Attribute conversions:

| Java API | DRMAA C attribute/value |
|---|---|
| `setRemoteCommand` etc. | scalar string attributes |
| `setArgs` | `drmaa_v_argv` vector |
| `setJobEnvironment` | `drmaa_v_env`, entries as `key=value` |
| `setEmail` | `drmaa_v_email` vector |
| `setBlockEmail` | `"1"` / `"0"` |
| `setJoinFiles` | `"y"` / `"n"` |
| `setJobSubmissionState` | `"drmaa_hold"` / `"drmaa_active"` |
| wallclock/run limits | seconds in Java, `h:m:s` in C |
| `setStartTime` / `setDeadlineTime` | `PartialTimestampFormat` text |

Passing `null` to a setter clears the Java mirror and passes `NULL` to
`drmaa_set_attribute` / `drmaa_set_vector_attribute`. slurm-drmaa accepts
`NULL` as a clear. SGE rejects `NULL` for template attributes; with SGE, the
backend error is mapped to an exception instead of a clear.

### Slurm / slurm-drmaa notes

* **Paths need `host:path`.** slurm-drmaa requires a colon in
  `drmaa_input_path`, `drmaa_output_path`, and `drmaa_error_path`. Use
  `:$drmaa_hd_ph$/file`, `:/tmp/out`, etc. Without a colon slurm-drmaa returns
  `DRMAA_ERRNO_INVALID_ATTRIBUTE_FORMAT`, which maps to
  `InvalidAttributeFormatException`.
* **`drmaa_block_email` discrepancy.** The DRMAA specification and SGE treat
  `"1"` as "block e-mail" and `"0"` as "do not block". slurm-drmaa (up to at
  least 1.1.6 / current master) checks these values in the opposite way
  (`"0"` blocks and deletes `mail_user`; `"1"` does not block). Also,
  slurm-drmaa sets `mail_type` to BEGIN, END, and FAIL whenever an address is
  in `drmaa_v_email`, and its block path leaves `mail_type` set. Slurm then
  fills the empty `MailUser` with the submitting user name, so mail is still
  requested. To make `setBlockEmail(true)` block e-mail on Slurm, the bridge
  detects a slurm-drmaa backend from `drmaa_get_DRMAA_implementation()` (it
  contains `DRMAA for Slurm` or `slurm-drmaa`), sends the inverted
  `drmaa_block_email` value on the C wire, and withholds the `drmaa_v_email`
  vector from the backend while e-mail is blocked. The Java mirror keeps the
  logical value and the addresses, so `getBlockEmail()` and `getEmail()`
  return what was set from Java, and unblocking restores the vector on the
  wire. SGE receives the specification-correct value and the address vector.
  The single workaround flag controls both the inverted value and the
  withheld vector. If a future slurm-drmaa release fixes both behaviors,
  disable the workaround with `-Ddrmaa.block_email.workaround=false`; keep it
  enabled for a release that fixes only one of them. Set it to `true` to
  force it on for a custom build whose implementation string is different.
* **Time limits.** `setHardWallclockTimeLimit` sends `h:m:s`
  (`drmaa_wct_hlimit`). slurm-drmaa parses this to whole minutes and ignores
  seconds. `drmaa_wct_slimit`, `drmaa_duration_hlimit`, and
  `drmaa_duration_slimit` are not supported by slurm-drmaa and throw
  `UnsupportedAttributeException`. `drmaa_deadline_time` and
  `drmaa_transfer_files` are also unsupported by slurm-drmaa and throw
  `UnsupportedAttributeException`.
* **Template attribute names.** For slurm-drmaa the supported set is the 13
  scalar attributes (`remote_command`, `js_state`, `wd`, `job_category`,
  `native_specification`, `block_email`, `start_time`, `job_name`,
  `input_path`, `output_path`, `error_path`, `join_files`, `wct_hlimit`) and
  the 3 vector attributes (`v_argv`, `v_env`, `v_email`).
* **No `drmaa_get_num_*`.** The bridge only uses `drmaa_get_next_*`. The
  `get_num_*` functions have different ABI signatures in SGE (`int *`) and
  slurm-drmaa (`size_t *`), so avoiding them keeps one JNI binary compatible
  with both. End-of-iteration is accepted as either
  `DRMAA_ERRNO_NO_MORE_ELEMENTS` (25, slurm-drmaa) or
  `DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE` (14, SGE).
* **Contact and version strings.** `getDrmSystem()` and
  `getDrmaaImplementation()` call `drmaa_get_DRM_system()` and
  `drmaa_get_DRMAA_implementation()`. `getContact()` calls
  `drmaa_get_contact()` (slurm-drmaa returns an empty string).
  `getVersion()` returns DRMAA Java API version `1.0`, matching the reference
  binding.
* **No resource usage.** If `drmaa_wait` returns `DRMAA_ERRNO_NO_RUSAGE` (24),
  the job is still reported as completed and `JobInfo.getResourceUsage()`
  returns `null`.

### SGE notes

The same jar works with an SGE `libdrmaa` by pointing `drmaa.library` (or
`DRMAA_LIBRARY_PATH`) at SGE's `libdrmaa.so`. SGE's supported-attribute list
determines which optional attributes work; for example, delegated file staging
may expose `drmaa_transfer_files`, and SGE versions that enable
`drmaa_wct_hlimit` will accept hard wallclock limits. SGE contact strings and
all SGE error codes are passed through by the same bridge.

## Error mapping

DRMAA C error codes map to the standard Java exceptions:

| Code | Error | Java exception |
|---:|---|---|
| 0 | Success | none |
| 1 | Internal error | `InternalException` (runtime) |
| 2 | DRM communication failure | `DrmCommunicationException` |
| 3 | Authorization failure | `AuthorizationException` |
| 4 | Invalid argument | `IllegalArgumentException` (runtime) |
| 5 | No active session | `NoActiveSessionException` |
| 6 | No memory | `OutOfMemoryError` |
| 7 | Invalid contact string | `InvalidContactStringException` |
| 8 | Default contact string error | `DefaultContactStringException` |
| 9 | No default contact string | `NoDefaultContactStringException` |
| 10 | DRM system init failed | `DrmsInitException` |
| 11 | Already active session | `AlreadyActiveSessionException` |
| 12 | DRM system exit error | `DrmsExitException` |
| 13 | Invalid attribute format | `InvalidAttributeFormatException` |
| 14 | Invalid attribute value | `InvalidAttributeValueException` |
| 15 | Conflicting attribute values | `ConflictingAttributeValuesException` |
| 16 | Try later | `TryLaterException` |
| 17 | Denied by DRM | `DeniedByDrmException` |
| 18 | Invalid job | `InvalidJobException` |
| 19 | Resume inconsistent state | `ResumeInconsistentStateException` |
| 20 | Suspend inconsistent state | `SuspendInconsistentStateException` |
| 21 | Hold inconsistent state | `HoldInconsistentStateException` |
| 22 | Release inconsistent state | `ReleaseInconsistentStateException` |
| 23 | Exit timeout | `ExitTimeoutException` |
| 24 | No rusage | handled in `wait` as completed with `null` rusage |
| 25 | No more elements | iteration terminator; otherwise `InternalException` |
| other | unknown | `InternalException` |

Java-only failures not coming from the C API:

* Invalid or deleted template, or a template passed to the wrong session:
  `InvalidJobTemplateException`.
* Unsupported template attribute: `UnsupportedAttributeException`.
* Null required arguments: `NullPointerException`.
* A job that did not exit normally: `JobInfo.getExitStatus()` throws
  `IllegalStateException`. A job not terminated by a signal:
  `JobInfo.getTerminatingSignal()` throws `IllegalStateException`.
* Empty `synchronize` list: returns immediately.
* `getContact()`, `getDrmSystem()`, and `getDrmaaImplementation()` cannot throw
  checked exceptions in the Java API; if the C call fails, the mapped DRMAA
  exception is wrapped in `InternalException`.

## Tests

`mvn test` runs 50 JUnit 5 tests against the in-memory stub DRMAA C library
(`native/test/stub_drmaa.c`), not against a real scheduler. The stub implements
the DRMAA C API surface, mimics slurm-drmaa's unset-attribute and `host:path`
checks, and identifies itself as `DRMAA for Slurm (stub) 1.0` so the
block-email workaround path is exercised. Tests cover:

* service discovery and session lifecycle (`init`, double `init`, `exit`,
  `exit` without init, invalid contact, templates cleaned up at exit);
* all DRMAA error codes 1–25 and an unknown code, using the stub's
  `--stub-error=N` native-specification option;
* every job template attribute, null clearing, Java defaults, unsupported
  optional attributes, invalid values, deletion, identity, foreign templates,
  the `drmaa_block_email` wire polarity and withheld `drmaa_v_email` vector
  on a Slurm backend, and the slurm-drmaa path-format rejection at submission;
* job submission, exit status, signal/core dump, abort, missing rusage,
  `TIMEOUT_NO_WAIT` timeout, `JOB_IDS_SESSION_ANY`, bulk job submission;
* control transitions and all four inconsistent-state errors, session-wide
  control, terminate;
* synchronization, timeouts, `dispose`, session-all, unknown job IDs, and
  empty job lists; SGE-style `DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE` iteration
  termination via the stub's `stub-sge-mode` contact string;
* native loader configuration in fresh child JVMs: colon-separated
  `-Ddrmaa.library`, directory search, `DRMAA_LIBRARY_PATH`, explicit
  `-Ddrmaa.jni.library`, the `drmaa.block_email.workaround=false` override
  (both wire attributes),
  global symbol visibility for scheduler plugins (the test plugin resolves a
  stub symbol), and clear errors for missing libraries.

Stub behavior hints (passed in the `native_specification` attribute):

| Option | Effect |
|---|---|
| `--stub-error=N` | `runJob` / `runBulkJobs` fail with DRMAA C error `N` |
| `--stub-exit=N` | job exits normally with status `N` (default 0) |
| `--stub-signal=TERM` | job is terminated by that signal |
| `--stub-core` | job produced a core dump |
| `--stub-abort` | job was aborted before running |
| `--stub-no-rusage` | `drmaa_wait` returns `DRMAA_ERRNO_NO_RUSAGE` |
| `--stub-pending` | job stays queued; `wait(..., 0)` returns `ExitTimeoutException` |

The loader tests launch `com.sun.grid.drmaa.LoaderProbe` in separate JVMs so
each run gets a fresh native load state and fresh system properties/environment.

## Limitations and notes

* **Real cluster testing:** this project was built and tested on macOS arm64
  with the stub backend only. It has not been run against an actual Slurm or
  SGE cluster here. `examples/SlurmVerify.java` compiles; its colon-rule and
  control checks pass against the stub backend, but the output-file path
  checks and e-mail checks need a real slurm-drmaa backend. Verify against
  your cluster's slurm-drmaa/Slurm version with the commands above.
* **Platform support:** the Makefile supports Linux (`.so`) and macOS
  (`.dylib`). The loader requires `dlopen`/`dlsym` on a POSIX-like platform.
* **One session per JVM:** as in the C DRMAA API, there is one active DRMAA
  session per process. `SessionFactory.getSession()` always returns the same
  `SessionImpl` object.
* **Backend path is read once:** `libdrmaa` is loaded and cached on the first
  native call in a JVM. Changing `-Ddrmaa.library` after that has no effect.
* **Template lifetime:** `exit()` deletes any native job templates that are
  still alive before calling `drmaa_exit()`.
* **Thread safety:** template operations are synchronized on the template
  object. The JNI template table and library loading are guarded by mutexes.
  Session lifecycle calls are not internally serialized, matching DRMAA's
  single-session model.

## Licenses

* `src/main/java/org/ggf/drmaa/` is copied unmodified from
  `hpc-gridware/drmaa-java` and keeps its Sun Industry Standards Source License
  v1.2 headers; see `License_SISSL_v1-2.txt`.
* The new Java implementation, JNI bridge, loader, stub, build files, and tests
  are licensed under the Apache License, Version 2.0; see
  `License_APACHE_v2-0.txt`.
