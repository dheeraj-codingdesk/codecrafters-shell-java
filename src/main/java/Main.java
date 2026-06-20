import java.io.*;
import java.nio.file.*;
import java.util.*;

public class Main {

    static String cwd = System.getProperty("user.dir");
    static final Set<String> BUILTINS = Set.of("exit", "echo", "type", "pwd", "cd", "jobs");
    static final TreeMap<Integer, Job> jobTable = new TreeMap<>();

    record Job(int id, Process proc, String cmd) {}

    static int allocId() {
        for (int i = 1; ; i++) if (!jobTable.containsKey(i)) return i;
    }

    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        while (true) {
            reapJobs();
            System.out.print("$ ");
            System.out.flush();
            String line = reader.readLine();
            if (line == null) break;
            line = line.trim();
            if (line.isEmpty()) continue;
            execute(line);
        }
    }

    static void reapJobs() {
        List<Integer> done = new ArrayList<>();
        for (var e : jobTable.entrySet())
            if (!e.getValue().proc().isAlive()) done.add(e.getKey());
        Collections.sort(done);
        for (int id : done) {
            Job j = jobTable.remove(id);
            System.out.println("[" + id + "] Done\t\t\t\t" + j.cmd());
            System.out.flush();
        }
    }

    static List<String> tokenize(String s) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\'') {
                i++;
                while (i < s.length() && s.charAt(i) != '\'') cur.append(s.charAt(i++));
                if (i < s.length()) i++;
            } else if (c == '"') {
                i++;
                while (i < s.length() && s.charAt(i) != '"') {
                    if (s.charAt(i) == '\\' && i + 1 < s.length()) {
                        char n = s.charAt(i + 1);
                        if (n == '"' || n == '\\' || n == '$' || n == '`' || n == '\n') { cur.append(n); i += 2; }
                        else { cur.append('\\'); i++; }
                    } else cur.append(s.charAt(i++));
                }
                if (i < s.length()) i++;
            } else if (c == '\\') {
                if (i + 1 < s.length()) { cur.append(s.charAt(i + 1)); i += 2; }
                else i++;
            } else if (c == ' ' || c == '\t') {
                if (!cur.isEmpty()) { tokens.add(cur.toString()); cur = new StringBuilder(); }
                i++;
            } else if (c == '>') {
                if (!cur.isEmpty()) { tokens.add(cur.toString()); cur = new StringBuilder(); }
                StringBuilder op = new StringBuilder(">");
                i++;
                if (i < s.length() && s.charAt(i) == '>') { op.append('>'); i++; }
                tokens.add(op.toString());
            } else if ((c == '1' || c == '2') && cur.isEmpty() && i + 1 < s.length() && s.charAt(i + 1) == '>') {
                StringBuilder op = new StringBuilder();
                op.append(c); i++;
                op.append('>'); i++;
                if (i < s.length() && s.charAt(i) == '>') { op.append('>'); i++; }
                tokens.add(op.toString());
            } else {
                cur.append(c); i++;
            }
        }
        if (!cur.isEmpty()) tokens.add(cur.toString());
        return tokens;
    }

    static List<String> splitOnPipe(String line) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == '\'') {
                cur.append(c); i++;
                while (i < line.length() && line.charAt(i) != '\'') cur.append(line.charAt(i++));
                if (i < line.length()) { cur.append(line.charAt(i)); i++; }
            } else if (c == '"') {
                cur.append(c); i++;
                while (i < line.length() && line.charAt(i) != '"') {
                    if (line.charAt(i) == '\\' && i + 1 < line.length()) {
                        cur.append(line.charAt(i)); cur.append(line.charAt(i + 1)); i += 2;
                    } else cur.append(line.charAt(i++));
                }
                if (i < line.length()) { cur.append(line.charAt(i)); i++; }
            } else if (c == '\\') {
                cur.append(c);
                if (i + 1 < line.length()) { cur.append(line.charAt(i + 1)); i += 2; } else i++;
            } else if (c == '|') {
                parts.add(cur.toString()); cur = new StringBuilder(); i++;
            } else {
                cur.append(c); i++;
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    static class Cmd {
        List<String> args = new ArrayList<>();
        String stdoutFile, stderrFile;
        boolean stdoutAppend, stderrAppend;
    }

    static final Set<String> REDIRECT_OPS = Set.of(">", "1>", ">>", "1>>", "2>", "2>>");

    static Cmd parseCmd(String seg) {
        Cmd cmd = new Cmd();
        List<String> toks = tokenize(seg.trim());
        for (int i = 0; i < toks.size(); i++) {
            String t = toks.get(i);
            if (REDIRECT_OPS.contains(t) && i + 1 < toks.size()) {
                String f = toks.get(i + 1);
                switch (t) {
                    case ">", "1>" -> { cmd.stdoutFile = f; cmd.stdoutAppend = false; }
                    case ">>", "1>>" -> { cmd.stdoutFile = f; cmd.stdoutAppend = true; }
                    case "2>" -> { cmd.stderrFile = f; cmd.stderrAppend = false; }
                    case "2>>" -> { cmd.stderrFile = f; cmd.stderrAppend = true; }
                }
                i++;
            } else {
                cmd.args.add(t);
            }
        }
        return cmd;
    }

    static void execute(String line) throws Exception {
        boolean bg = false;
        String trimmed = line.trim();
        if (trimmed.endsWith("&")) {
            bg = true;
            line = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        List<String> segs = splitOnPipe(line);
        if (segs.size() == 1) {
            Cmd cmd = parseCmd(segs.get(0));
            if (cmd.args.isEmpty()) return;
            runSingle(cmd, bg);
        } else {
            runPipeline(segs);
        }
    }

    static File resolveFile(String path) {
        File f = new File(path);
        if (!f.isAbsolute()) f = new File(cwd, path);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        return f;
    }

    static void runSingle(Cmd cmd, boolean bg) throws Exception {
        String name = cmd.args.get(0);
        if (BUILTINS.contains(name)) {
            runBuiltin(cmd, System.out, System.err);
            return;
        }
        String exe = findExe(name);
        if (exe == null) { System.err.println(name + ": command not found"); return; }

        ProcessBuilder pb = new ProcessBuilder();
        List<String> fullArgs = new ArrayList<>();
        fullArgs.add(exe);
        fullArgs.addAll(cmd.args.subList(1, cmd.args.size()));
        pb.command(fullArgs);
        pb.directory(new File(cwd));
        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);

        if (cmd.stdoutFile != null)
            pb.redirectOutput(cmd.stdoutAppend
                ? ProcessBuilder.Redirect.appendTo(resolveFile(cmd.stdoutFile))
                : ProcessBuilder.Redirect.to(resolveFile(cmd.stdoutFile)));
        else pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);

        if (cmd.stderrFile != null)
            pb.redirectError(cmd.stderrAppend
                ? ProcessBuilder.Redirect.appendTo(resolveFile(cmd.stderrFile))
                : ProcessBuilder.Redirect.to(resolveFile(cmd.stderrFile)));
        else pb.redirectError(ProcessBuilder.Redirect.INHERIT);

        Process proc = pb.start();
        if (bg) {
            int id = allocId();
            String cmdStr = String.join(" ", cmd.args);
            jobTable.put(id, new Job(id, proc, cmdStr));
            System.out.println("[" + id + "] " + proc.pid());
            System.out.flush();
        } else {
            proc.waitFor();
        }
    }

    static void runBuiltin(Cmd cmd, PrintStream defaultOut, PrintStream defaultErr) throws Exception {
        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        PrintStream usedOut = defaultOut;
        PrintStream usedErr = defaultErr;

        if (cmd.stdoutFile != null)
            usedOut = new PrintStream(new FileOutputStream(resolveFile(cmd.stdoutFile), cmd.stdoutAppend));
        if (cmd.stderrFile != null)
            usedErr = new PrintStream(new FileOutputStream(resolveFile(cmd.stderrFile), cmd.stderrAppend));

        System.setOut(usedOut);
        System.setErr(usedErr);

        try {
            String name = cmd.args.get(0);
            List<String> args = cmd.args.subList(1, cmd.args.size());
            switch (name) {
                case "exit" -> {
                    int code = args.isEmpty() ? 0 : Integer.parseInt(args.get(0));
                    System.exit(code);
                }
                case "echo" -> System.out.println(String.join(" ", args));
                case "type" -> {
                    for (String a : args) {
                        if (BUILTINS.contains(a)) System.out.println(a + " is a shell builtin");
                        else {
                            String p = findExe(a);
                            if (p != null) System.out.println(a + " is " + p);
                            else System.out.println(a + ": not found");
                        }
                    }
                }
                case "pwd" -> System.out.println(cwd);
                case "cd" -> {
                    String target;
                    if (args.isEmpty() || args.get(0).equals("~")) {
                        target = System.getProperty("user.home");
                    } else {
                        target = args.get(0);
                        if (target.startsWith("~/")) target = System.getProperty("user.home") + target.substring(1);
                    }
                    Path p = Paths.get(cwd).resolve(target).normalize();
                    if (Files.isDirectory(p)) cwd = p.toString();
                    else System.err.println("cd: " + args.get(0) + ": No such file or directory");
                }
                case "jobs" -> {
                    for (var e : jobTable.entrySet()) {
                        Job j = e.getValue();
                        String status = j.proc().isAlive() ? "Running" : "Done";
                        System.out.println("[" + j.id() + "] " + status + "\t\t\t\t" + j.cmd());
                    }
                }
            }
        } finally {
            System.setOut(origOut);
            System.setErr(origErr);
            if (usedOut != defaultOut && usedOut != origOut) usedOut.close();
            if (usedErr != defaultErr && usedErr != origErr) usedErr.close();
        }
    }

    static void runPipeline(List<String> segs) throws Exception {
        List<Cmd> cmds = new ArrayList<>();
        for (String s : segs) {
            Cmd c = parseCmd(s);
            if (!c.args.isEmpty()) cmds.add(c);
        }
        if (cmds.isEmpty()) return;

        byte[] data = null;

        for (int i = 0; i < cmds.size(); i++) {
            Cmd cmd = cmds.get(i);
            boolean isLast = (i == cmds.size() - 1);
            boolean isFirst = (i == 0);

            if (BUILTINS.contains(cmd.args.get(0))) {
                if (isLast) {
                    runBuiltin(cmd, System.out, System.err);
                } else {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    PrintStream ps = new PrintStream(baos);
                    runBuiltin(cmd, ps, System.err);
                    ps.flush();
                    data = baos.toByteArray();
                }
            } else {
                String exe = findExe(cmd.args.get(0));
                if (exe == null) {
                    System.err.println(cmd.args.get(0) + ": command not found");
                    data = new byte[0];
                    continue;
                }

                ProcessBuilder pb = new ProcessBuilder();
                List<String> fullArgs = new ArrayList<>();
                fullArgs.add(exe);
                fullArgs.addAll(cmd.args.subList(1, cmd.args.size()));
                pb.command(fullArgs);
                pb.directory(new File(cwd));

                pb.redirectInput(isFirst ? ProcessBuilder.Redirect.INHERIT : ProcessBuilder.Redirect.PIPE);

                if (isLast) {
                    if (cmd.stdoutFile != null)
                        pb.redirectOutput(cmd.stdoutAppend
                            ? ProcessBuilder.Redirect.appendTo(resolveFile(cmd.stdoutFile))
                            : ProcessBuilder.Redirect.to(resolveFile(cmd.stdoutFile)));
                    else pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);

                    if (cmd.stderrFile != null)
                        pb.redirectError(cmd.stderrAppend
                            ? ProcessBuilder.Redirect.appendTo(resolveFile(cmd.stderrFile))
                            : ProcessBuilder.Redirect.to(resolveFile(cmd.stderrFile)));
                    else pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                } else {
                    pb.redirectOutput(ProcessBuilder.Redirect.PIPE);
                    pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                }

                Process proc = pb.start();

                if (!isFirst && data != null) {
                    final byte[] feedData = data;
                    Thread feeder = new Thread(() -> {
                        try (OutputStream os = proc.getOutputStream()) {
                            os.write(feedData);
                        } catch (IOException ignored) {}
                    });
                    feeder.start();
                    feeder.join();
                }

                if (isLast) {
                    proc.waitFor();
                } else {
                    data = proc.getInputStream().readAllBytes();
                    proc.waitFor();
                }
            }
        }
    }

    static String findExe(String name) {
        if (name.startsWith("/") || name.startsWith("./") || name.startsWith("../")) {
            File f = new File(name);
            if (!f.isAbsolute()) f = new File(cwd, name);
            return (f.exists() && f.canExecute()) ? f.getAbsolutePath() : null;
        }
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String dir : path.split(File.pathSeparator)) {
            File f = new File(dir, name);
            if (f.exists() && f.canExecute()) return f.getAbsolutePath();
        }
        return null;
    }
}
