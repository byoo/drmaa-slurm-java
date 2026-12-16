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
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import java.util.regex.*;

import org.ggf.drmaa.*;

/**
 * Small self-checking example for a real Slurm cluster with slurm-drmaa.
 * It checks file paths, job control (hold, release, terminate), and e-mail
 * fields in `scontrol show job`. Files use --workdir, which must be shared
 * with the compute nodes.
 */
public final class SlurmVerify {
    private static final String OUT = "DRMAA_STDOUT_MARKER";
    private static final String ERR = "DRMAA_STDERR_MARKER";
    private static final String IN_1 = "DRMAA_INPUT_LINE_1";
    private static final String IN_2 = "DRMAA_INPUT_LINE_2";

    private final Path dir;
    private final String email;
    private final String nativeSpec;
    private final long timeout;
    private int passed = 0;
    private int failed = 0;

    private SlurmVerify(Path dir, String email, String nativeSpec, long timeout) {
        this.dir = dir.toAbsolutePath().normalize();
        this.email = email;
        this.nativeSpec = nativeSpec;
        this.timeout = timeout;
    }

    public static void main(String[] args) throws Exception {
        boolean modeGiven = args.length > 0 && !args[0].startsWith("-");
        String mode = modeGiven ? args[0] : "all";
        Path workDir = null;
        String email = null;
        String nativeSpec = null;
        long timeout = 180L;
        try {
            for (int i = modeGiven ? 1 : 0; i < args.length; i++) {
                String opt = args[i];
                if (opt.equals("-h") || opt.equals("--help")) {
                    usage();
                    return;
                }
                String val = value(args, ++i, opt);
                if (opt.equals("--workdir")) workDir = Paths.get(val);
                else if (opt.equals("--email")) email = val;
                else if (opt.equals("--native-spec")) nativeSpec = val;
                else if (opt.equals("--timeout")) timeout = Long.parseLong(val);
                else throw new IllegalArgumentException("unknown option: " + opt);
            }
            if (!Arrays.asList("paths", "control", "email", "all").contains(mode)) {
                throw new IllegalArgumentException("unknown mode: " + mode);
            }
            if (workDir == null) throw new IllegalArgumentException("--workdir is required");
            if (timeout <= 0) throw new IllegalArgumentException("--timeout must be positive");
            if ((mode.equals("email") || mode.equals("all"))
                    && (email == null || email.trim().isEmpty())) {
                throw new IllegalArgumentException("--email is required for mode " + mode);
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage() + "\n");
            usage();
            System.exit(2);
            return;
        }

        Session session = SessionFactory.getFactory().getSession();
        session.init(null);
        int status = 0;
        try {
            System.out.println("DRMAA implementation: " + session.getDrmaaImplementation());
            System.out.println("DRM system: " + session.getDrmSystem());
            System.out.println("Work directory: " + workDir.toAbsolutePath().normalize());
            System.out.println();

            final SlurmVerify verify = new SlurmVerify(workDir, email, nativeSpec, timeout);
            Files.createDirectories(verify.dir);
            verify.check("backend reports slurm-drmaa", () -> {
                String impl = session.getDrmaaImplementation();
                require(impl != null && impl.toLowerCase(Locale.ROOT).contains("slurm"),
                        "getDrmaaImplementation() returned [" + impl + "]");
            });
            if (mode.equals("paths") || mode.equals("all")) verify.runPaths(session);
            if (mode.equals("control") || mode.equals("all")) verify.runControl(session);
            if (mode.equals("email") || mode.equals("all")) verify.runEmail(session);
            System.out.println();
            System.out.println("Summary: " + verify.passed + " passed, " + verify.failed + " failed");
            if (verify.failed > 0) status = 1;
        } finally {
            session.exit();
        }
        System.exit(status);
    }

    // File paths: separate files, joined files, and the colon format rule.

    private void runPaths(final Session session) throws IOException {
        System.out.println("Paths section: files are in " + dir);
        final Path input = dir.resolve("input.txt");
        final Path ioScript = dir.resolve("paths.sh");
        final Path streamsScript = dir.resolve("streams.sh");
        final Path out = dir.resolve("paths.out");
        final Path err = dir.resolve("paths.err");
        final Path joined = dir.resolve("joined.out");
        write(input, IN_1 + "\n" + IN_2 + "\n");
        write(ioScript, "#!/bin/sh\nprintf '" + OUT + "\\n'\n/bin/cat\n"
                + "printf '" + ERR + "\\n' >&2\n");
        write(streamsScript, "#!/bin/sh\nprintf '" + OUT + "\\n'\n"
                + "printf '" + ERR + "\\n' >&2\n");

        check("paths: separate input, output, and error files", () -> {
            JobTemplate jt = template(session, "drmaa-verify-paths", "/bin/sh", ioScript.toString());
            try {
                jt.setInputPath(":" + input);
                jt.setOutputPath(":" + out);
                jt.setErrorPath(":" + err);
                jt.setJoinFiles(false);
                Files.deleteIfExists(out);
                Files.deleteIfExists(err);
                runOk(session, jt);
                require(Files.exists(out), "missing " + out + " (is --workdir shared with compute nodes?)");
                require(Files.exists(err), "missing " + err);
                String stdout = read(out);
                String stderr = read(err);
                require(stdout.contains(OUT) && stdout.contains(IN_1) && stdout.contains(IN_2)
                        && !stdout.contains(ERR), "unexpected stdout [" + preview(stdout) + "]");
                require(stderr.contains(ERR) && !stderr.contains(OUT),
                        "unexpected stderr [" + preview(stderr) + "]");
                System.out.println("      stdout: " + out + "\n      stderr: " + err);
            } finally {
                delete(session, jt);
            }
        });

        check("paths: joinFiles merges stderr into stdout", () -> {
            JobTemplate jt = template(session, "drmaa-verify-join", "/bin/sh", streamsScript.toString());
            try {
                // slurm-drmaa requires outputPath when joinFiles is true; both streams go there.
                jt.setJoinFiles(true);
                jt.setOutputPath(":" + joined);
                Files.deleteIfExists(joined);
                runOk(session, jt);
                require(Files.exists(joined), "missing " + joined + " (is --workdir shared with compute nodes?)");
                String all = read(joined);
                require(all.contains(OUT) && all.contains(ERR),
                        "joined file lacks stream markers [" + preview(all) + "]");
                System.out.println("      joined file: " + joined);
            } finally {
                delete(session, jt);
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
                throw new AssertionError("runJob accepted an output path without a colon: " + jobId);
            } finally {
                if (jobId != null) terminateQuietly(session, jobId);
                delete(session, jt);
            }
        });
        System.out.println();
    }

    // Job control: submit on hold, release, then terminate and wait.

    private void runControl(final Session session) {
        System.out.println("Control section: /bin/sleep 300 on hold, then release and terminate.");
        check("control: submit on hold, release, terminate", () -> {
            JobTemplate jt = template(session, "drmaa-verify-control", "/bin/sleep", "300");
            String jobId = null;
            try {
                jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
                jt.setOutputPath(":" + dir.resolve("control.out"));
                jt.setErrorPath(":" + dir.resolve("control.err"));
                jobId = session.runJob(jt);
                System.out.println("      job id: " + jobId);

                int status = poll(session, jobId, s -> isHeld(s) || s == Session.RUNNING
                        || s == Session.DONE || s == Session.FAILED);
                System.out.println("      status while held: " + statusName(status));
                require(isHeld(status), "expected USER_ON_HOLD or SYSTEM_ON_HOLD, got " + statusName(status));

                session.control(jobId, Session.RELEASE);
                status = poll(session, jobId, s -> s == Session.RUNNING || s == Session.QUEUED_ACTIVE
                        || s == Session.DONE || s == Session.FAILED || s == Session.UNDETERMINED);
                System.out.println("      status after RELEASE: " + statusName(status));
                require(status == Session.RUNNING || status == Session.QUEUED_ACTIVE,
                        "expected RUNNING or QUEUED_ACTIVE after RELEASE, got " + statusName(status));

                session.control(jobId, Session.TERMINATE);
                JobInfo info = waitFor(session, jobId, 60L);
                jobId = null;
                System.out.println("      after TERMINATE: " + termination(info));
                System.out.println("      resource usage: "
                        + (info.getResourceUsage() == null ? "(none)" : info.getResourceUsage()));
                // wait() returned, so the job ended. A pending job cancelled by
                // TERMINATE can report exit status 0 in slurm-drmaa, so any
                // returned JobInfo is accepted here.
            } finally {
                if (jobId != null) terminateQuietly(session, jobId);
                delete(session, jt);
            }
        });
        System.out.println();
    }

    // E-mail: slurm-drmaa sets MailUser/MailType; blockEmail needs the bridge workaround.

    private void runEmail(final Session session) {
        System.out.println("Email section: held jobs are checked with `scontrol show job`.");
        check("email: blockEmail=false keeps MailUser and MailType", () -> checkEmail(session, false));
        check("email: blockEmail=true clears MailUser (workaround)", () -> checkEmail(session, true));
        System.out.println();
    }

    private void checkEmail(Session session, boolean block) throws Exception {
        String name = block ? "drmaa-verify-email-block" : "drmaa-verify-email-allow";
        JobTemplate jt = template(session, name, "/bin/sleep", "300");
        String jobId = null;
        try {
            jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
            jt.setOutputPath(":" + dir.resolve(name + ".out"));
            jt.setErrorPath(":" + dir.resolve(name + ".err"));
            jt.setEmail(Collections.singleton(email));
            jt.setBlockEmail(block);
            require(jt.getBlockEmail() == block, "getBlockEmail() returned " + jt.getBlockEmail());

            jobId = session.runJob(jt);
            System.out.println("      job id: " + jobId + " (held, blockEmail=" + block + ")");
            String show = scontrolShowJob(jobId);
            String mailUser = field(show, "MailUser");
            String mailType = field(show, "MailType");
            System.out.println("      MailUser=" + (mailUser == null ? "(missing)" : mailUser)
                    + " MailType=" + (mailType == null ? "(missing)" : mailType));
            if (block) {
                require(mailUser == null || !mailUser.contains(email),
                        "expected MailUser to be cleared, got " + mailUser
                        + " (for a custom backend build, try -Ddrmaa.block_email.workaround=true)");
            } else {
                require(email.equals(mailUser), "expected MailUser=" + email + ", got " + mailUser);
                String type = mailType == null ? "" : mailType.toUpperCase(Locale.ROOT);
                require(type.contains("BEGIN") && type.contains("END") && type.contains("FAIL"),
                        "expected MailType with BEGIN, END, and FAIL, got " + mailType);
            }

            session.control(jobId, Session.TERMINATE);
            JobInfo info = waitFor(session, jobId, 60L);
            jobId = null;
            System.out.println("      terminated held job: " + termination(info));
        } finally {
            if (jobId != null) terminateQuietly(session, jobId);
            delete(session, jt);
        }
    }

    private static String scontrolShowJob(String jobId) throws Exception {
        Path temp = Files.createTempFile("drmaa-scontrol-", ".txt");
        try {
            Process process;
            try {
                process = new ProcessBuilder("scontrol", "show", "job", jobId)
                        .redirectErrorStream(true).redirectOutput(temp.toFile()).start();
            } catch (IOException e) {
                throw new AssertionError("cannot run scontrol: " + e.getMessage());
            }
            try {
                if (!process.waitFor(30L, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new AssertionError("`scontrol show job " + jobId + "` timed out");
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                throw e;
            }
            String output = read(temp);
            if (process.exitValue() != 0) {
                throw new AssertionError("`scontrol show job " + jobId + "` failed: " + output.trim());
            }
            return output;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    // Job and template helpers.

    private JobTemplate template(Session session, String name, String command, String... args)
            throws DrmaaException {
        JobTemplate jt = session.createJobTemplate();
        try {
            jt.setJobName(name);
            jt.setRemoteCommand(command);
            jt.setArgs(Arrays.asList(args));
            if (nativeSpec != null && !nativeSpec.trim().isEmpty()) {
                jt.setNativeSpecification(nativeSpec);
            }
            return jt;
        } catch (DrmaaException | RuntimeException e) {
            delete(session, jt);
            throw e;
        }
    }

    private JobInfo runOk(Session session, JobTemplate jt) throws Exception {
        String jobId = session.runJob(jt);
        System.out.println("      job id: " + jobId);
        JobInfo info;
        try {
            info = waitFor(session, jobId, timeout);
        } catch (Exception | AssertionError e) {
            terminateQuietly(session, jobId);
            throw e;
        }
        System.out.println("      " + termination(info));
        require(info.hasExited() && !info.wasAborted() && !info.hasSignaled()
                && info.getExitStatus() == 0, "expected exit status 0: " + termination(info));
        return info;
    }

    private static JobInfo waitFor(Session session, String jobId, long seconds) throws DrmaaException {
        try {
            return session.wait(jobId, seconds);
        } catch (ExitTimeoutException e) {
            throw new AssertionError("job " + jobId + " did not finish within " + seconds
                    + " s; check `squeue -j " + jobId + "`");
        }
    }

    private int poll(Session session, String jobId, IntPredicate stop) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        while (true) {
            int status = session.getJobProgramStatus(jobId);
            if (stop.test(status) || System.nanoTime() >= deadline) return status;
            Thread.sleep(500L);
        }
    }

    private static void terminateQuietly(Session session, String jobId) {
        try {
            session.control(jobId, Session.TERMINATE);
            session.wait(jobId, 30L);
        } catch (DrmaaException e) {
            System.err.println("WARN: cleanup of job " + jobId + " failed; check `squeue -j "
                    + jobId + "` or run `scancel " + jobId + "`: " + message(e));
        }
    }

    private static void delete(Session session, JobTemplate jt) {
        try {
            session.deleteJobTemplate(jt);
        } catch (DrmaaException e) {
            System.err.println("WARN: deleteJobTemplate failed: " + message(e));
        }
    }

    // Small reporting helpers.

    private interface Check {
        void run() throws Exception;
    }

    private void check(String name, Check check) {
        try {
            check.run();
            passed++;
            System.out.println("PASS  " + name);
        } catch (AssertionError | Exception e) {
            failed++;
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            System.out.println("FAIL  " + name + ": " + message(e));
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static boolean isHeld(int status) {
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
            case Session.DONE: return "DONE";
            case Session.FAILED: return "FAILED";
            default: return "OTHER(0x" + Integer.toHexString(status) + ")";
        }
    }

    private static String termination(JobInfo info) throws DrmaaException {
        StringBuilder sb = new StringBuilder("exited=").append(info.hasExited());
        if (info.hasExited()) sb.append(" exitStatus=").append(info.getExitStatus());
        sb.append(" signaled=").append(info.hasSignaled());
        if (info.hasSignaled()) sb.append(" signal=").append(info.getTerminatingSignal());
        return sb.append(" aborted=").append(info.wasAborted()).toString();
    }

    private static String field(String show, String name) {
        Matcher matcher = Pattern.compile("(?m)(?:^|\\s)" + Pattern.quote(name) + "=(\\S+)").matcher(show);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String message(Throwable t) {
        String msg = t.getMessage();
        if (t instanceof AssertionError) return msg == null || msg.isEmpty() ? "check failed" : msg;
        return msg == null || msg.isEmpty() ? t.getClass().getSimpleName()
                : t.getClass().getSimpleName() + ": " + msg;
    }

    private static String preview(String text) {
        String flat = text.replace("\r", "\\r").replace("\n", "\\n");
        return flat.length() > 160 ? flat.substring(0, 160) + "..." : flat;
    }

    private static void write(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    // Command line helpers.

    private static String value(String[] args, int index, String option) {
        if (index >= args.length) throw new IllegalArgumentException("missing value for " + option);
        return args[index];
    }

    private static void usage() {
        System.out.println("Usage: SlurmVerify [paths|control|email|all] --workdir DIR [options]");
        System.out.println("  --email ADDRESS      required for email and all");
        System.out.println("  --timeout SECONDS    job wait timeout (default 180)");
        System.out.println("  --native-spec SPEC   extra slurm-drmaa options, for example");
        System.out.println("                       \"--partition=debug --account=myacct\"");
        System.out.println("The work directory must be on a filesystem shared with compute nodes.");
    }
}
