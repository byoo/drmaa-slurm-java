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

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import java.util.regex.*;

import org.ggf.drmaa.*;

/** Small real-cluster check of file paths, job control, and e-mail fields in scontrol. */
public final class SlurmVerify {
    private static final String OUT = "DRMAA_STDOUT_MARKER";
    private static final String ERR = "DRMAA_STDERR_MARKER";
    private static final String IN_1 = "DRMAA_INPUT_LINE_1";
    private static final String IN_2 = "DRMAA_INPUT_LINE_2";
    private static final long WAIT_SECONDS = 180L;

    private final Session session;
    private final Path dir;
    private final String email;
    private final String nativeSpec;
    private int passed, failed;

    private SlurmVerify(Session session, Path dir, String email, String nativeSpec) {
        this.session = session;
        this.dir = dir;
        this.email = email;
        this.nativeSpec = nativeSpec;
    }

    public static void main(String[] args) throws Exception {
        String workDir = null, email = null, nativeSpec = null;
        try {
            for (int i = 0; i < args.length; i += 2) {
                String opt = args[i];
                if (opt.equals("-h") || opt.equals("--help")) { usage(); return; }
                if (i + 1 >= args.length) throw new IllegalArgumentException("missing value for " + opt);
                if (opt.equals("--workdir")) workDir = args[i + 1];
                else if (opt.equals("--email")) email = args[i + 1];
                else if (opt.equals("--native-spec")) nativeSpec = args[i + 1];
                else throw new IllegalArgumentException("unknown option: " + opt);
            }
            if (workDir == null) throw new IllegalArgumentException("--workdir is required");
            if (email == null || email.trim().isEmpty()) throw new IllegalArgumentException("--email is required");
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage() + "\n");
            usage();
            System.exit(2);
            return;
        }
        Path dir = Paths.get(workDir).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Session session = SessionFactory.getFactory().getSession();
        session.init(null);
        int status = 0;
        try {
            System.out.println("DRMAA implementation: " + session.getDrmaaImplementation());
            System.out.println("DRM system: " + session.getDrmSystem());
            System.out.println("Work directory: " + dir + "\n");
            SlurmVerify v = new SlurmVerify(session, dir, email, nativeSpec);
            v.check("paths: separate input, output, and error files", v::pathFiles);
            v.check("paths: joinFiles merges stderr into stdout", v::pathJoin);
            v.check("paths: path without colon is rejected", v::pathColon);
            v.check("control: submit on hold, release, terminate", v::control);
            v.check("email: blockEmail=false keeps MailUser and MailType", () -> v.email(false));
            v.check("email: blockEmail=true hides MailUser and MailType (workaround)", () -> v.email(true));
            System.out.println("\nSummary: " + v.passed + " passed, " + v.failed + " failed");
            status = v.failed == 0 ? 0 : 1;
        } finally {
            session.exit();
        }
        System.exit(status);
    }

    private void pathFiles() throws Exception {
        Path in = dir.resolve("input.txt"), out = dir.resolve("paths.out"), err = dir.resolve("paths.err");
        Files.write(in, (IN_1 + "\n" + IN_2 + "\n").getBytes(StandardCharsets.UTF_8));
        JobTemplate jt = template("drmaa-verify-paths", "/bin/sh", "-c",
                "printf \"" + OUT + "\\n\"; /bin/cat; printf \"" + ERR + "\\n\" >&2");
        try {
            jt.setInputPath(":" + in);
            jt.setOutputPath(":" + out);
            jt.setErrorPath(":" + err);
            jt.setJoinFiles(false);
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
            runOk(jt);
            require(Files.exists(out) && Files.exists(err),
                    "missing output files (is --workdir shared with compute nodes?)");
            String stdout = new String(Files.readAllBytes(out), StandardCharsets.UTF_8);
            String stderr = new String(Files.readAllBytes(err), StandardCharsets.UTF_8);
            require(stdout.contains(OUT) && stdout.contains(IN_1) && stdout.contains(IN_2)
                    && !stdout.contains(ERR), "unexpected stdout [" + stdout + "]");
            require(stderr.contains(ERR) && !stderr.contains(OUT), "unexpected stderr [" + stderr + "]");
            System.out.println("      stdout: " + out + "\n      stderr: " + err);
        } finally {
            delete(jt);
        }
    }

    private void pathJoin() throws Exception {
        Path joined = dir.resolve("joined.out");
        JobTemplate jt = template("drmaa-verify-join", "/bin/sh", "-c",
                "printf \"" + OUT + "\\n\"; printf \"" + ERR + "\\n\" >&2");
        try {
            // slurm-drmaa requires outputPath when joinFiles is true; both streams go there.
            jt.setJoinFiles(true);
            jt.setOutputPath(":" + joined);
            Files.deleteIfExists(joined);
            runOk(jt);
            require(Files.exists(joined),
                    "missing " + joined + " (is --workdir shared with compute nodes?)");
            String all = new String(Files.readAllBytes(joined), StandardCharsets.UTF_8);
            require(all.contains(OUT) && all.contains(ERR), "joined file lacks markers [" + all + "]");
            System.out.println("      joined file: " + joined);
        } finally {
            delete(jt);
        }
    }

    private void pathColon() throws Exception {
        JobTemplate jt = session.createJobTemplate();
        try {
            jt.setRemoteCommand("/bin/true");
            jt.setJobName("drmaa-verify-bad-path");
            jt.setOutputPath("missing-colon.out");
            try {
                String jobId = session.runJob(jt);
                terminateQuietly(jobId);
                throw new AssertionError("runJob accepted an output path without a colon: " + jobId);
            } catch (InvalidAttributeFormatException expected) {
                System.out.println("      rejected as expected");
            }
        } finally {
            delete(jt);
        }
    }

    private void control() throws Exception {
        JobTemplate jt = template("drmaa-verify-control", "/bin/sleep", "300");
        String jobId = null;
        try {
            jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
            jt.setOutputPath(":" + dir.resolve("control.out"));
            jt.setErrorPath(":" + dir.resolve("control.err"));
            jobId = session.runJob(jt);
            System.out.println("      job id: " + jobId);
            int st = poll(jobId, s -> isHeld(s) || s == Session.RUNNING
                    || s == Session.DONE || s == Session.FAILED);
            System.out.println("      status while held: " + statusName(st));
            require(isHeld(st), "expected a held state, got " + statusName(st));
            session.control(jobId, Session.RELEASE);
            st = poll(jobId, s -> s == Session.RUNNING || s == Session.QUEUED_ACTIVE
                    || s == Session.DONE || s == Session.FAILED || s == Session.UNDETERMINED);
            System.out.println("      status after RELEASE: " + statusName(st));
            require(st == Session.RUNNING || st == Session.QUEUED_ACTIVE,
                    "expected RUNNING or QUEUED_ACTIVE after RELEASE, got " + statusName(st));
            session.control(jobId, Session.TERMINATE);
            waitFor(jobId, 60L);
            jobId = null;
            System.out.println("      terminated job");
            // wait() returned, so the job ended. A pending job cancelled by TERMINATE
            // can report exit status 0 in slurm-drmaa, so any returned JobInfo is accepted.
        } finally {
            if (jobId != null) terminateQuietly(jobId);
            delete(jt);
        }
    }

    private void email(boolean block) throws Exception {
        String name = block ? "drmaa-verify-email-block" : "drmaa-verify-email-allow";
        JobTemplate jt = template(name, "/bin/sleep", "300");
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
                // slurm-drmaa must get no address vector, so it sets no
                // mail type and scontrol omits both fields.
                require(mailUser == null && mailType == null,
                        "expected MailUser and MailType to be absent, got MailUser="
                        + mailUser + " MailType=" + mailType
                        + " (for a custom backend build, try -Ddrmaa.block_email.workaround=true)");
            } else {
                require(email.equals(mailUser), "expected MailUser=" + email + ", got " + mailUser);
                String type = mailType == null ? "" : mailType.toUpperCase(Locale.ROOT);
                require(type.contains("BEGIN") && type.contains("END") && type.contains("FAIL"),
                        "expected MailType with BEGIN, END, and FAIL, got " + mailType);
            }
            session.control(jobId, Session.TERMINATE);
            waitFor(jobId, 60L);
            jobId = null;
            System.out.println("      terminated held job");
        } finally {
            if (jobId != null) terminateQuietly(jobId);
            delete(jt);
        }
    }

    private static String scontrolShowJob(String jobId) throws Exception {
        Path out = Files.createTempFile("drmaa-scontrol-", ".txt");
        try {
            Process p = new ProcessBuilder("scontrol", "show", "job", jobId)
                    .redirectErrorStream(true).redirectOutput(out.toFile()).start();
            try {
                if (!p.waitFor(30L, TimeUnit.SECONDS))
                    throw new AssertionError("`scontrol show job " + jobId + "` timed out");
            } finally {
                if (p.isAlive()) p.destroyForcibly();
            }
            String text = new String(Files.readAllBytes(out), StandardCharsets.UTF_8);
            if (p.exitValue() != 0)
                throw new AssertionError("`scontrol show job " + jobId + "` failed: " + text.trim());
            return text;
        } finally {
            Files.deleteIfExists(out);
        }
    }

    private JobTemplate template(String name, String command, String... args) throws DrmaaException {
        JobTemplate jt = session.createJobTemplate();
        try {
            jt.setJobName(name);
            jt.setRemoteCommand(command);
            jt.setArgs(Arrays.asList(args));
            if (nativeSpec != null && !nativeSpec.trim().isEmpty()) jt.setNativeSpecification(nativeSpec);
            return jt;
        } catch (DrmaaException | RuntimeException e) {
            delete(jt);
            throw e;
        }
    }

    private void runOk(JobTemplate jt) throws Exception {
        String jobId = session.runJob(jt);
        System.out.println("      job id: " + jobId);
        JobInfo info;
        try {
            info = waitFor(jobId, WAIT_SECONDS);
        } catch (Exception | AssertionError e) {
            terminateQuietly(jobId);
            throw e;
        }
        require(info.hasExited() && !info.wasAborted() && !info.hasSignaled()
                && info.getExitStatus() == 0, "expected exit status 0");
    }

    private JobInfo waitFor(String jobId, long seconds) throws DrmaaException {
        try { return session.wait(jobId, seconds); }
        catch (ExitTimeoutException e) {
            throw new AssertionError("job " + jobId + " did not finish within " + seconds
                    + " s (" + jobDetails(jobId) + "); check `scontrol show job " + jobId + "`");
        }
    }

    private static String jobDetails(String jobId) {
        try {
            String show = scontrolShowJob(jobId);
            StringBuilder out = new StringBuilder();
            appendField(out, "JobState", field(show, "JobState"));
            appendField(out, "Reason", field(show, "Reason"));
            appendField(out, "Partition", field(show, "Partition"));
            appendField(out, "Account", field(show, "Account"));
            return out.length() == 0 ? "no scontrol details" : out.toString();
        } catch (Exception | AssertionError e) {
            return "scontrol failed: " + e.getMessage();
        }
    }

    private static void appendField(StringBuilder out, String name, String value) {
        if (value != null) {
            if (out.length() > 0) out.append(' ');
            out.append(name).append('=').append(value);
        }
    }

    private int poll(String jobId, IntPredicate stop) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (true) {
            int st = session.getJobProgramStatus(jobId);
            if (stop.test(st) || System.nanoTime() >= deadline) return st;
            Thread.sleep(500L);
        }
    }

    private void terminateQuietly(String jobId) {
        try { session.control(jobId, Session.TERMINATE); }
        catch (DrmaaException e) { System.err.println("WARN: cancel job with: scancel " + jobId); }
    }

    private void delete(JobTemplate jt) {
        try { session.deleteJobTemplate(jt); }
        catch (DrmaaException e) { System.err.println("WARN: deleteJobTemplate failed: " + e.getMessage()); }
    }

    private interface Check { void run() throws Exception; }

    private void check(String name, Check check) {
        try { check.run(); passed++; System.out.println("PASS  " + name); }
        catch (AssertionError | Exception e) {
            failed++;
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            System.out.println("FAIL  " + name + ": " + (e instanceof AssertionError ? e.getMessage()
                    : e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static boolean isHeld(int st) {
        return st == Session.USER_ON_HOLD || st == Session.SYSTEM_ON_HOLD
                || st == Session.USER_SYSTEM_ON_HOLD;
    }

    private static String statusName(int st) {
        if (isHeld(st)) return st == Session.USER_ON_HOLD ? "USER_ON_HOLD"
                : st == Session.SYSTEM_ON_HOLD ? "SYSTEM_ON_HOLD" : "USER_SYSTEM_ON_HOLD";
        return st == Session.QUEUED_ACTIVE ? "QUEUED_ACTIVE" : st == Session.RUNNING ? "RUNNING"
                : st == Session.DONE ? "DONE" : st == Session.FAILED ? "FAILED"
                : st == Session.UNDETERMINED ? "UNDETERMINED" : "UNKNOWN(" + st + ")";
    }

    private static String field(String show, String name) {
        Matcher m = Pattern.compile("(?m)(?:^|\\s)" + Pattern.quote(name) + "=(\\S+)").matcher(show);
        return m.find() ? m.group(1) : null;
    }

    private static void usage() {
        System.out.println("Usage: SlurmVerify --workdir DIR --email ADDRESS [--native-spec SPEC]\n"
                + "  DIR: shared directory; ADDRESS: checked with scontrol; SPEC: slurm-drmaa options\n"
                + "  Example: --native-spec \"--partition=debug --account=myacct\"");
    }
}
