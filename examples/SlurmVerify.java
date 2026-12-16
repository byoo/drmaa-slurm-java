/*
 * Copyright 2026 The drmaa-slurm-java authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.ggf.drmaa.DrmaaException;
import org.ggf.drmaa.ExitTimeoutException;
import org.ggf.drmaa.InvalidAttributeFormatException;
import org.ggf.drmaa.JobInfo;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SessionFactory;

/**
 * Small self-checking example for a real Slurm cluster with slurm-drmaa.
 * It checks file paths (input, output, error, joined output, colon rule),
 * job control (hold, release, terminate), and e-mail fields in
 * {@code scontrol show job} (blockEmail false and true).
 * All files go to {@code --workdir}, which must be shared with compute nodes.
 */
public final class SlurmVerify {
    private static final String OUT_MARKER = "DRMAA_STDOUT_MARKER";
    private static final String ERR_MARKER = "DRMAA_STDERR_MARKER";
    private static final String IN_LINE_1 = "DRMAA_INPUT_LINE_1";
    private static final String IN_LINE_2 = "DRMAA_INPUT_LINE_2";
    private static final long QUEUED_GRACE_MILLIS = 10000L;
    private static final long TERMINATE_WAIT_SECONDS = 60L;
    private static final long CLEANUP_WAIT_SECONDS = 30L;

    private final Path workDir;
    private final String email;
    private final String nativeSpec;
    private final long timeoutSeconds;
    private final String scontrol;
    private int passed = 0;
    private int failed = 0;

    private SlurmVerify(Options opts) {
        this.workDir = opts.workDir.toAbsolutePath().normalize();
        this.email = opts.email;
        this.nativeSpec = opts.nativeSpec;
        this.timeoutSeconds = opts.timeoutSeconds;
        this.scontrol = opts.scontrol;
    }

    public static void main(String[] args) {
        Options opts;
        try {
            opts = parseOptions(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage() + "\n");
            printUsage(System.err);
            System.exit(2);
            return;
        }
        if (opts.help) {
            printUsage(System.out);
            return;
        }
        System.exit(run(opts));
    }

    private static int run(Options opts) {
        Session session = SessionFactory.getFactory().getSession();
        try {
            session.init(null);
        } catch (DrmaaException e) {
            System.err.println("ERROR: session.init failed: " + describe(e));
            return 1;
        }
        int status = 0;
        try {
            System.out.println("DRMAA implementation: " + session.getDrmaaImplementation());
            System.out.println("DRM system: " + session.getDrmSystem());
            String contact = session.getContact();
            System.out.println("Contact: " + (contact == null || contact.isEmpty() ? "(empty)" : contact));
            System.out.println("Java API version: " + session.getVersion());
            if (opts.workDir != null) {
                System.out.println("Work directory: " + opts.workDir.toAbsolutePath().normalize());
            }
            if (!opts.mode.equals("info")) {
                System.out.println("Job wait timeout: " + opts.timeoutSeconds + " s");
            }
            System.out.println();

            if (!opts.mode.equals("info")) {
                final SlurmVerify verify = new SlurmVerify(opts);
                verify.check("backend reports slurm-drmaa", () -> {
                    String impl = session.getDrmaaImplementation();
                    require(impl != null && impl.toLowerCase(Locale.ROOT).contains("slurm"),
                            "getDrmaaImplementation() returned [" + impl + "]");
                });
                if (verify.prepareWorkDir()) {
                    if (opts.mode.equals("paths") || opts.mode.equals("all")) {
                        verify.runPaths(session);
                    }
                    if (opts.mode.equals("control") || opts.mode.equals("all")) {
                        verify.runControl(session);
                    }
                    if (opts.mode.equals("email") || opts.mode.equals("all")) {
                        verify.runEmail(session);
                    }
                }
                System.out.println();
                System.out.println("Summary: " + verify.passed + " passed, " + verify.failed + " failed");
                if (verify.failed > 0) {
                    status = 1;
                }
            }
        } catch (RuntimeException e) {
            System.err.println("ERROR: " + describe(e));
            e.printStackTrace(System.err);
            status = 1;
        } finally {
            try {
                session.exit();
            } catch (DrmaaException e) {
                System.err.println("ERROR: session.exit failed: " + describe(e));
                status = 1;
            }
        }
        return status;
    }

    private boolean prepareWorkDir() {
        try {
            Files.createDirectories(workDir);
            return true;
        } catch (IOException e) {
            failed++;
            System.out.println("FAIL  prepare work directory " + workDir + ": " + describe(e));
            return false;
        }
    }

    // ------------------------------------------------------------------
    // File paths
    // ------------------------------------------------------------------

    private void runPaths(final Session session) {
        System.out.println("Paths section: files are in " + workDir);
        final Path input = workDir.resolve("input.txt");
        final Path ioScript = workDir.resolve("paths.sh");
        final Path streamsScript = workDir.resolve("streams.sh");
        final Path out = workDir.resolve("paths.out");
        final Path err = workDir.resolve("paths.err");
        final Path joined = workDir.resolve("joined.out");
        try {
            writeFile(input, IN_LINE_1 + "\n" + IN_LINE_2 + "\n");
            writeFile(ioScript, "#!/bin/sh\nprintf '" + OUT_MARKER + "\\n'\n/bin/cat\n"
                    + "printf '" + ERR_MARKER + "\\n' >&2\n");
            writeFile(streamsScript, "#!/bin/sh\nprintf '" + OUT_MARKER + "\\n'\n"
                    + "printf '" + ERR_MARKER + "\\n' >&2\n");
        } catch (IOException e) {
            failed++;
            System.out.println("FAIL  paths: prepare files: " + describe(e));
            return;
        }

        check("paths: separate input, output, and error files", () -> {
            JobTemplate jt = createTemplate(session, "drmaa-verify-paths", "/bin/sh",
                    Collections.singletonList(ioScript.toString()));
            try {
                jt.setInputPath(":" + input);
                jt.setOutputPath(":" + out);
                jt.setErrorPath(":" + err);
                jt.setJoinFiles(false);
                Files.deleteIfExists(out);
                Files.deleteIfExists(err);

                JobInfo info = submitAndWait(session, jt);
                require(info.hasExited() && !info.wasAborted() && !info.hasSignaled()
                        && info.getExitStatus() == 0,
                        "expected normal exit status 0: " + describeTermination(info));
                require(Files.exists(out), "missing stdout file " + out
                        + " (is --workdir shared with compute nodes?)");
                require(Files.exists(err), "missing stderr file " + err);
                String stdout = readFile(out);
                String stderr = readFile(err);
                require(stdout.contains(OUT_MARKER) && stdout.contains(IN_LINE_1)
                        && stdout.contains(IN_LINE_2) && !stdout.contains(ERR_MARKER),
                        "unexpected stdout [" + preview(stdout) + "]");
                require(stderr.contains(ERR_MARKER) && !stderr.contains(OUT_MARKER),
                        "unexpected stderr [" + preview(stderr) + "]");
                System.out.println("      stdout file: " + out);
                System.out.println("      stderr file: " + err);
            } finally {
                deleteTemplateQuietly(session, jt);
            }
        });

        check("paths: joinFiles merges stderr into stdout", () -> {
            JobTemplate jt = createTemplate(session, "drmaa-verify-join", "/bin/sh",
                    Collections.singletonList(streamsScript.toString()));
            try {
                // slurm-drmaa requires outputPath for joinFiles and puts both streams there.
                jt.setJoinFiles(true);
                jt.setOutputPath(":" + joined);
                Files.deleteIfExists(joined);

                JobInfo info = submitAndWait(session, jt);
                require(info.hasExited() && !info.wasAborted() && !info.hasSignaled()
                        && info.getExitStatus() == 0,
                        "expected normal exit status 0: " + describeTermination(info));
                require(Files.exists(joined), "missing joined file " + joined
                        + " (is --workdir shared with compute nodes?)");
                String all = readFile(joined);
                require(all.contains(OUT_MARKER) && all.contains(ERR_MARKER),
                        "joined file lacks stream markers [" + preview(all) + "]");
                System.out.println("      joined stdout+stderr file: " + joined);
            } finally {
                deleteTemplateQuietly(session, jt);
            }
        });

        check("paths: path without colon is rejected", () -> {
            JobTemplate jt = session.createJobTemplate();
            String jobId = null;
            try {
                jt.setRemoteCommand("/bin/true");
                jt.setJobName("drmaa-verify-bad-path");
                jt.setOutputPath("missing-colon.out");
                try {
                    jobId = session.runJob(jt);
                } catch (InvalidAttributeFormatException expected) {
                    System.out.println("      got InvalidAttributeFormatException");
                    return;
                }
                throw new AssertionError("runJob accepted an output path without a colon"
                        + " (job " + jobId + ")");
            } finally {
                if (jobId != null) {
                    cleanupJob(session, jobId);
                }
                deleteTemplateQuietly(session, jt);
            }
        });
        System.out.println();
    }

    // ------------------------------------------------------------------
    // Job control
    // ------------------------------------------------------------------

    private void runControl(final Session session) {
        System.out.println("Control section: /bin/sleep 300 on hold, then release and terminate.");
        check("control: submit on hold, release, terminate", () -> {
            JobTemplate jt = createTemplate(session, "drmaa-verify-control", "/bin/sleep",
                    Collections.singletonList("300"));
            String jobId = null;
            try {
                jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
                jt.setOutputPath(":" + workDir.resolve("control.out"));
                jt.setErrorPath(":" + workDir.resolve("control.err"));
                jobId = session.runJob(jt);
                System.out.println("      job id: " + jobId + " (submitted on hold)");

                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
                int status = session.getJobProgramStatus(jobId);
                while (!isHeldStatus(status) && status != Session.RUNNING
                        && status != Session.DONE && status != Session.FAILED
                        && System.nanoTime() < deadline) {
                    Thread.sleep(500L);
                    status = session.getJobProgramStatus(jobId);
                }
                System.out.println("      status while held: " + statusName(status));
                require(isHeldStatus(status),
                        "expected USER_ON_HOLD or SYSTEM_ON_HOLD, got " + statusName(status));

                session.control(jobId, Session.RELEASE);
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
                long queuedSince = 0L;
                status = session.getJobProgramStatus(jobId);
                while (status != Session.RUNNING) {
                    long now = System.nanoTime();
                    if (status == Session.QUEUED_ACTIVE) {
                        if (queuedSince == 0L) {
                            queuedSince = now;
                        }
                        if (now - queuedSince >= TimeUnit.MILLISECONDS.toNanos(QUEUED_GRACE_MILLIS)) {
                            break;
                        }
                    } else if (status == Session.DONE || status == Session.FAILED
                            || status == Session.UNDETERMINED
                            || (!isHeldStatus(status) && status != Session.QUEUED_ACTIVE)) {
                        break;
                    }
                    if (now >= deadline) {
                        break;
                    }
                    Thread.sleep(1000L);
                    status = session.getJobProgramStatus(jobId);
                }
                System.out.println("      status after RELEASE: " + statusName(status));
                require(status == Session.RUNNING || status == Session.QUEUED_ACTIVE,
                        "expected RUNNING or QUEUED_ACTIVE after RELEASE, got " + statusName(status));
                if (status == Session.QUEUED_ACTIVE) {
                    System.out.println("      note: job left hold but was still queued after 10 s;"
                            + " use --native-spec to select a free partition for a RUNNING check");
                }

                session.control(jobId, Session.TERMINATE);
                JobInfo info = waitForCompletion(session, jobId, TERMINATE_WAIT_SECONDS);
                jobId = null;
                System.out.println("      after TERMINATE: " + describeTermination(info));
                System.out.println("      resource usage: "
                        + (info.getResourceUsage() == null ? "(none)" : info.getResourceUsage()));
                // wait() returned, so the job ended. A pending job cancelled by
                // TERMINATE can report exit status 0 on slurm-drmaa, so any
                // returned JobInfo is accepted here.
            } finally {
                if (jobId != null) {
                    cleanupJob(session, jobId);
                }
                deleteTemplateQuietly(session, jt);
            }
        });
        System.out.println();
    }

    // ------------------------------------------------------------------
    // E-mail
    // ------------------------------------------------------------------

    private void runEmail(final Session session) {
        System.out.println("Email section: held jobs are inspected with `scontrol show job`.");
        check("email: blockEmail=false keeps MailUser and MailType", () -> checkEmailRecord(session, false));
        check("email: blockEmail=true clears MailUser (workaround)", () -> checkEmailRecord(session, true));
        System.out.println();
    }

    private void checkEmailRecord(Session session, boolean block) throws Exception {
        String jobName = block ? "drmaa-verify-email-block" : "drmaa-verify-email-allow";
        JobTemplate jt = createTemplate(session, jobName, "/bin/sleep", Collections.singletonList("300"));
        String jobId = null;
        try {
            jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
            jt.setOutputPath(":" + workDir.resolve(jobName + ".out"));
            jt.setErrorPath(":" + workDir.resolve(jobName + ".err"));
            jt.setEmail(Collections.singleton(email));
            jt.setBlockEmail(block);
            require(jt.getBlockEmail() == block, "getBlockEmail() returned " + jt.getBlockEmail());

            jobId = session.runJob(jt);
            System.out.println("      job id: " + jobId + " (held, blockEmail=" + block
                    + ", email=" + email + ")");
            String show = scontrolShowJob(jobId);
            String mailUser = extractField(show, "MailUser");
            String mailType = extractField(show, "MailType");
            System.out.println("      scontrol: JobState=" + field(show, "JobState")
                    + " Reason=" + field(show, "Reason")
                    + " MailUser=" + field(show, "MailUser")
                    + " MailType=" + field(show, "MailType"));

            if (!block) {
                require(email.equals(mailUser), "expected MailUser=" + email
                        + " from `scontrol show job " + jobId + "`, got " + field(show, "MailUser"));
                String type = mailType == null ? "" : mailType.toUpperCase(Locale.ROOT);
                require(type.contains("BEGIN") && type.contains("END") && type.contains("FAIL"),
                        "expected MailType with BEGIN, END, and FAIL, got " + field(show, "MailType"));
            } else {
                require(mailUser == null || !mailUser.contains(email),
                        "expected MailUser to be cleared when blockEmail=true, but"
                        + " `scontrol show job " + jobId + "` shows " + field(show, "MailUser")
                        + " (for a custom backend build, try -Ddrmaa.block_email.workaround=true)");
            }

            session.control(jobId, Session.TERMINATE);
            JobInfo info = waitForCompletion(session, jobId, TERMINATE_WAIT_SECONDS);
            jobId = null;
            System.out.println("      terminated held job: " + describeTermination(info));
        } finally {
            if (jobId != null) {
                cleanupJob(session, jobId);
            }
            deleteTemplateQuietly(session, jt);
        }
    }

    private String scontrolShowJob(String jobId) throws Exception {
        String shownCommand = scontrol + " show job " + jobId;
        Path temp = Files.createTempFile("drmaa-scontrol-", ".txt");
        try {
            Process process;
            try {
                process = new ProcessBuilder(Arrays.asList(scontrol, "show", "job", jobId))
                        .redirectErrorStream(true).redirectOutput(temp.toFile()).start();
            } catch (IOException e) {
                throw new AssertionError("cannot run `" + shownCommand + "`: " + e.getMessage()
                        + " (pass --scontrol /path/to/scontrol)");
            }
            try {
                if (!process.waitFor(30L, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new AssertionError("`" + shownCommand + "` timed out after 30 s");
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                throw e;
            }
            String output = new String(Files.readAllBytes(temp), StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                throw new AssertionError("`" + shownCommand + "` failed with exit code "
                        + process.exitValue() + ": " + output.trim());
            }
            return output;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    // ------------------------------------------------------------------
    // Job and template helpers
    // ------------------------------------------------------------------

    private JobTemplate createTemplate(Session session, String jobName, String remoteCommand,
            List<String> args) throws DrmaaException {
        JobTemplate jt = session.createJobTemplate();
        try {
            jt.setRemoteCommand(remoteCommand);
            jt.setArgs(args);
            jt.setJobName(jobName);
            if (nativeSpec != null && !nativeSpec.trim().isEmpty()) {
                jt.setNativeSpecification(nativeSpec);
            }
            return jt;
        } catch (DrmaaException e) {
            deleteTemplateQuietly(session, jt);
            throw e;
        } catch (RuntimeException e) {
            deleteTemplateQuietly(session, jt);
            throw e;
        }
    }

    private JobInfo submitAndWait(Session session, JobTemplate jt) throws Exception {
        String jobId = session.runJob(jt);
        System.out.println("      job id: " + jobId);
        try {
            JobInfo info = waitForCompletion(session, jobId, timeoutSeconds);
            System.out.println("      termination: " + describeTermination(info));
            return info;
        } catch (Exception e) {
            cleanupJob(session, jobId);
            throw e;
        } catch (AssertionError e) {
            cleanupJob(session, jobId);
            throw e;
        }
    }

    private static JobInfo waitForCompletion(Session session, String jobId, long waitSeconds)
            throws Exception {
        try {
            return session.wait(jobId, waitSeconds);
        } catch (ExitTimeoutException e) {
            throw new AssertionError("job " + jobId + " did not finish within " + waitSeconds
                    + " s; check `squeue -j " + jobId
                    + "` and rerun with a larger --timeout or --native-spec");
        }
    }

    private static void cleanupJob(Session session, String jobId) {
        try {
            session.control(jobId, Session.TERMINATE);
        } catch (Exception e) {
            System.err.println("WARN: could not terminate job " + jobId + ": " + describe(e));
        }
        try {
            session.wait(jobId, CLEANUP_WAIT_SECONDS);
        } catch (Exception e) {
            System.err.println("WARN: job " + jobId + " may still exist; check `squeue -j "
                    + jobId + "` or run `scancel " + jobId + "`");
        }
    }

    private static void deleteTemplateQuietly(Session session, JobTemplate jt) {
        try {
            session.deleteJobTemplate(jt);
        } catch (Exception e) {
            System.err.println("WARN: deleteJobTemplate failed: " + describe(e));
        }
    }

    // ------------------------------------------------------------------
    // Reporting and small helpers
    // ------------------------------------------------------------------

    private interface CheckedAction {
        void run() throws Exception;
    }

    private void check(String name, CheckedAction action) {
        try {
            action.run();
            passed++;
            System.out.println("PASS  " + name);
        } catch (AssertionError e) {
            failed++;
            System.out.println("FAIL  " + name + ": " + describe(e));
        } catch (Exception e) {
            failed++;
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            System.out.println("FAIL  " + name + ": " + describe(e));
            e.printStackTrace(System.out);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static boolean isHeldStatus(int status) {
        return status == Session.USER_ON_HOLD || status == Session.SYSTEM_ON_HOLD
                || status == Session.USER_SYSTEM_ON_HOLD;
    }

    private static String statusName(int status) {
        switch (status) {
            case Session.UNDETERMINED: return "UNDETERMINED";
            case Session.QUEUED_ACTIVE: return "QUEUED_ACTIVE";
            case Session.SYSTEM_ON_HOLD: return "SYSTEM_ON_HOLD";
            case Session.USER_ON_HOLD: return "USER_ON_HOLD";
            case Session.USER_SYSTEM_ON_HOLD: return "USER_SYSTEM_ON_HOLD";
            case Session.RUNNING: return "RUNNING";
            case Session.SYSTEM_SUSPENDED: return "SYSTEM_SUSPENDED";
            case Session.USER_SUSPENDED: return "USER_SUSPENDED";
            case Session.USER_SYSTEM_SUSPENDED: return "USER_SYSTEM_SUSPENDED";
            case Session.DONE: return "DONE";
            case Session.FAILED: return "FAILED";
            default: return String.format("UNKNOWN(0x%02x)", status);
        }
    }

    private static String describeTermination(JobInfo info) throws DrmaaException {
        StringBuilder sb = new StringBuilder();
        sb.append("exited=").append(info.hasExited());
        if (info.hasExited()) {
            sb.append(" exitStatus=").append(info.getExitStatus());
        }
        sb.append(" signaled=").append(info.hasSignaled());
        if (info.hasSignaled()) {
            sb.append(" signal=").append(info.getTerminatingSignal());
        }
        sb.append(" aborted=").append(info.wasAborted());
        return sb.toString();
    }

    private static String extractField(String scontrolOutput, String field) {
        Matcher matcher = Pattern.compile("(?m)(?:^|\\s)" + Pattern.quote(field) + "=(\\S+)")
                .matcher(scontrolOutput);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String field(String scontrolOutput, String name) {
        String value = extractField(scontrolOutput, name);
        return value == null ? "(missing)" : value;
    }

    private static String preview(String text) {
        String flat = text.replace("\r", "\\r").replace("\n", "\\n");
        return flat.length() > 200 ? flat.substring(0, 200) + "..." : flat;
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        if (t instanceof AssertionError) {
            return message == null || message.isEmpty() ? "check failed" : message;
        }
        String type = t.getClass().getSimpleName();
        return message == null || message.isEmpty() ? type : type + ": " + message;
    }

    private static void writeFile(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static String readFile(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Command line
    // ------------------------------------------------------------------

    private static final class Options {
        boolean help;
        String mode;
        Path workDir;
        String email;
        String nativeSpec;
        long timeoutSeconds = 180L;
        String scontrol = "scontrol";
    }

    private static Options parseOptions(String[] args) {
        Options opts = new Options();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("-h") || arg.equals("--help")) {
                opts.help = true;
                return opts;
            }
            if (!arg.startsWith("--")) {
                if (opts.mode != null) {
                    throw new IllegalArgumentException("unexpected argument: " + arg);
                }
                opts.mode = arg;
                continue;
            }
            String name = arg;
            String value = null;
            int eq = arg.indexOf('=');
            if (eq >= 0) {
                name = arg.substring(0, eq);
                value = arg.substring(eq + 1);
            }
            if (value == null) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("missing value for " + name);
                }
                value = args[++i];
            }
            switch (name) {
                case "--workdir": opts.workDir = Paths.get(value); break;
                case "--email": opts.email = value; break;
                case "--native-spec": opts.nativeSpec = value; break;
                case "--timeout": opts.timeoutSeconds = parsePositiveLong(value); break;
                case "--scontrol": opts.scontrol = value; break;
                default: throw new IllegalArgumentException("unknown option: " + name);
            }
        }
        if (opts.mode == null) {
            opts.mode = "all";
        }
        if (!Arrays.asList("info", "paths", "control", "email", "all").contains(opts.mode)) {
            throw new IllegalArgumentException("unknown mode: " + opts.mode);
        }
        if (opts.mode.equals("info")) {
            return opts;
        }
        if (opts.workDir == null) {
            throw new IllegalArgumentException("--workdir is required for mode " + opts.mode);
        }
        if (opts.mode.equals("email") || opts.mode.equals("all")) {
            if (opts.email == null || opts.email.trim().isEmpty()) {
                throw new IllegalArgumentException("--email is required for mode " + opts.mode);
            }
            if (opts.email.matches(".*\\s.*")) {
                throw new IllegalArgumentException("--email must be one address without whitespace");
            }
        }
        return opts;
    }

    private static long parsePositiveLong(String value) {
        long parsed;
        try {
            parsed = Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number: " + value);
        }
        if (parsed <= 0L) {
            throw new IllegalArgumentException("must be greater than zero: " + value);
        }
        return parsed;
    }

    private static void printUsage(PrintStream out) {
        out.println("Usage: SlurmVerify [info|paths|control|email|all] [options]");
        out.println();
        out.println("  info     print DRMAA backend details (no jobs)");
        out.println("  paths    check input, output, error, joined output, colon paths");
        out.println("  control  check submit on hold, release, and terminate");
        out.println("  email    check MailUser/MailType via scontrol, blockEmail false/true");
        out.println("  all      paths + control + email (default; requires --email)");
        out.println();
        out.println("Options: --workdir DIR --email ADDRESS --timeout SECONDS");
        out.println("         --native-spec SPEC --scontrol PATH --help");
        out.println("The work directory must be on a filesystem shared with compute nodes.");
    }
}
