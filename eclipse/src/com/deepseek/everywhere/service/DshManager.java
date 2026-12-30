package com.deepseek.everywhere.service;

import com.deepseek.everywhere.Activator;
import com.deepseek.everywhere.console.EverywhereConsole;
import com.deepseek.everywhere.model.HarnessStatus;
import com.deepseek.everywhere.model.HarnessStatusListener;
import com.deepseek.everywhere.preferences.PreferenceConstants;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * Gerenciador autônomo do processo EveryWhere Harness (`ewh` / `dsh`) para o Eclipse IDE.
 * Fornece ciclo de vida, auto-recuperação (exit code 1), detecção de URL e monitoramento.
 */
public class DshManager {

    private static final DshManager INSTANCE = new DshManager();

    private Process currentProcess;
    private final List<HarnessStatusListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean installationInProgress = new AtomicBoolean(false);

    private volatile HarnessStatus status = HarnessStatus.CHECKING;
    private volatile String activeUrl = null;
    private volatile Integer activePort = null;
    private volatile String lastError = null;
    private volatile String lastCustomDshPath = "";

    private static final Pattern URL_DSH_REGEX = Pattern.compile("(?:ewh|dsh) web:\\s*(https?://\\S+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_FALLBACK_REGEX = Pattern.compile("(https?://(?:127\\.0\\.0\\.1|localhost):\\d+[^\\s\"'<>\\)]*)", Pattern.CASE_INSENSITIVE);

    private DshManager() {}

    public static DshManager getInstance() {
        return INSTANCE;
    }

    public HarnessStatus getStatus() {
        return status;
    }

    public String getActiveUrl() {
        return activeUrl;
    }

    public Integer getActivePort() {
        return activePort;
    }

    public String getLastError() {
        return lastError;
    }

    public void addListener(HarnessStatusListener listener) {
        listeners.add(listener);
        listener.onStatusChanged(status, activeUrl, activePort, lastError);
    }

    public void removeListener(HarnessStatusListener listener) {
        listeners.remove(listener);
    }

    private void setStatus(HarnessStatus newStatus, String url, Integer port, String error) {
        this.status = newStatus;
        this.activeUrl = url;
        this.activePort = port;
        this.lastError = error;
        for (HarnessStatusListener l : listeners) {
            try {
                l.onStatusChanged(newStatus, url, port, error);
            } catch (Exception ignored) {
            }
        }
    }

    public String resolveWorkspaceDirectory() {
        try {
            // 1. Tentar obter projeto a partir da seleção ativa
            IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (window != null) {
                IWorkbenchPage page = window.getActivePage();
                if (page != null) {
                    ISelection selection = page.getSelection();
                    if (selection instanceof IStructuredSelection) {
                        Object first = ((IStructuredSelection) selection).getFirstElement();
                        // Adapters cobre elementos que não são IResource diretamente (ex.: IJavaProject).
                        IResource resource = org.eclipse.core.runtime.Adapters.adapt(first, IResource.class);
                        if (resource != null) {
                            IProject proj = resource.getProject();
                            if (proj != null && proj.getLocation() != null) {
                                return proj.getLocation().toFile().getAbsolutePath();
                            }
                        }
                    }
                }
            }

            // 1b. Projeto da última seleção ou editor ativo (a view do DSH em foco não tem seleção).
            IProject remembered = WorkspaceFolderTracker.getLastProject();
            if (remembered != null) {
                return remembered.getLocation().toFile().getAbsolutePath();
            }

            // 2. Tentar primeiro projeto aberto no workspace
            IWorkspace workspace = ResourcesPlugin.getWorkspace();
            if (workspace != null && workspace.getRoot() != null) {
                IProject[] projects = workspace.getRoot().getProjects();
                for (IProject p : projects) {
                    if (p.isOpen() && p.getLocation() != null) {
                        return p.getLocation().toFile().getAbsolutePath();
                    }
                }
                if (workspace.getRoot().getLocation() != null) {
                    return workspace.getRoot().getLocation().toFile().getAbsolutePath();
                }
            }
        } catch (Exception ignored) {
        }

        String userDir = System.getProperty("user.dir");
        if (userDir != null && !userDir.isEmpty()) {
            return userDir;
        }
        return ".";
    }

    public String findDshExecutable(String customPath) {
        if (customPath != null && !customPath.trim().isEmpty()) {
            File f = new File(customPath.trim());
            if (f.exists()) {
                return f.getAbsolutePath();
            }
        }

        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String userHome = System.getProperty("user.home", "");

        if (isWindows) {
            String appData = System.getenv("APPDATA");
            String localAppData = System.getenv("LOCALAPPDATA");

            List<File> candidates = Arrays.asList(
                    new File(appData != null ? appData : "", "npm/ewh.cmd"),
                    new File(appData != null ? appData : "", "npm/dsh.cmd"),
                    new File(localAppData != null ? localAppData : "", "npm/ewh.cmd"),
                    new File(localAppData != null ? localAppData : "", "npm/dsh.cmd"),
                    new File(userHome, ".pnpm/ewh.cmd"),
                    new File(userHome, ".pnpm/dsh.cmd"),
                    new File(userHome, ".local/share/pnpm/ewh.cmd"),
                    new File(userHome, ".local/share/pnpm/dsh.cmd")
            );

            for (File c : candidates) {
                if (c.exists()) {
                    return c.getAbsolutePath();
                }
            }

            for (String cmd : Arrays.asList("ewh.cmd", "ewh", "dsh.cmd", "dsh")) {
                try {
                    Process proc = new ProcessBuilder("where.exe", cmd).start();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                        String line = r.readLine();
                        if (proc.waitFor(2, TimeUnit.SECONDS) && line != null && !line.trim().isEmpty()) {
                            File f = new File(line.trim());
                            if (f.exists()) return f.getAbsolutePath();
                        }
                    }
                } catch (Exception ignored) {}
            }

            return "ewh.cmd";
        } else {
            // Linux / macOS
            File nvmDir = new File(userHome, ".nvm/versions/node");
            if (nvmDir.exists() && nvmDir.isDirectory()) {
                File[] list = nvmDir.listFiles();
                if (list != null) {
                    Arrays.sort(list, (a, b) -> b.getName().compareTo(a.getName()));
                    for (File v : list) {
                        for (String bin : Arrays.asList("ewh", "dsh")) {
                            File candidate = new File(v, "bin/" + bin);
                            if (candidate.exists()) {
                                return candidate.getAbsolutePath();
                            }
                        }
                    }
                }
            }

            List<String> unixCandidates = Arrays.asList(
                    "/home/linux/.npm-global/bin/ewh",
                    userHome + "/.npm-global/bin/ewh",
                    userHome + "/.local/share/pnpm/ewh",
                    userHome + "/.local/bin/ewh",
                    "/usr/local/bin/ewh",
                    "/usr/bin/ewh",
                    "/home/linux/.npm-global/bin/dsh",
                    userHome + "/.npm-global/bin/dsh",
                    userHome + "/.local/share/pnpm/dsh",
                    userHome + "/.local/bin/dsh",
                    "/usr/local/bin/dsh",
                    "/usr/bin/dsh"
            );

            for (String path : unixCandidates) {
                File c = new File(path);
                if (c.exists()) {
                    return c.getAbsolutePath();
                }
            }

            for (String bin : Arrays.asList("ewh", "dsh")) {
                try {
                    Process proc = new ProcessBuilder("which", bin).start();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                        String line = r.readLine();
                        if (proc.waitFor(2, TimeUnit.SECONDS) && line != null && !line.trim().isEmpty()) {
                            File f = new File(line.trim());
                            if (f.exists()) return f.getAbsolutePath();
                        }
                    }
                } catch (Exception ignored) {}
            }

            return "ewh";
        }
    }

    public boolean isDshAvailable(String customPath) {
        return verifyVersion(findDshExecutable(customPath));
    }

    private boolean verifyVersion(String executable) {
        boolean batch = File.separatorChar == '\\' && executable.matches("(?i).*\\.(cmd|bat)");
        ProcessBuilder builder = batch
                ? new ProcessBuilder("cmd.exe", "/d", "/s", "/c", buildWindowsCommand(executable, List.of("--version")))
                : new ProcessBuilder(executable, "--version");
        try {
            Process probe = builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try {
                return probe.waitFor(10, TimeUnit.SECONDS) && probe.exitValue() == 0;
            } finally {
                if (probe.isAlive()) {
                    probe.descendants().forEach(ProcessHandle::destroyForcibly);
                    probe.destroyForcibly();
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.io.IOException ex) {
            return false;
        }
    }

    public void checkAvailability(String customPath, Consumer<Boolean> callback) {
        lastCustomDshPath = customPath != null ? customPath : "";
        setStatus(HarnessStatus.CHECKING, null, null, null);

        Thread checker = new Thread(() -> {
            boolean available = isDshAvailable(lastCustomDshPath);
            setStatus(available ? HarnessStatus.STOPPED : HarnessStatus.NOT_INSTALLED, null, null,
                    available ? null : "Connect EveryWhere runtime was not found. Install it to continue.");
            if (callback != null) callback.accept(available);
        }, "Connect EveryWhere runtime check");
        checker.setDaemon(true);
        checker.start();
    }

    private String findNpmExecutable() {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return "npm";

        List<File> candidates = new ArrayList<>();
        String programFiles = System.getenv("ProgramFiles");
        String programW6432 = System.getenv("ProgramW6432");
        String localAppData = System.getenv("LOCALAPPDATA");
        if (programFiles != null) candidates.add(new File(programFiles, "nodejs/npm.cmd"));
        if (programW6432 != null) candidates.add(new File(programW6432, "nodejs/npm.cmd"));
        if (localAppData != null) candidates.add(new File(localAppData, "Programs/nodejs/npm.cmd"));
        for (File candidate : candidates) {
            if (candidate.isFile()) return candidate.getAbsolutePath();
        }

        try {
            Process proc = new ProcessBuilder("where.exe", "npm.cmd").start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line = reader.readLine();
                if (proc.waitFor(2, TimeUnit.SECONDS) && line != null && new File(line.trim()).isFile()) {
                    return new File(line.trim()).getAbsolutePath();
                }
            }
        } catch (Exception ignored) {}
        return "npm.cmd";
    }

    private static String quoteWindowsCommandArgument(String value) {
        if (!value.matches(".*[\\s&|<>()^\"%!].*")) return value;
        return "\"" + value.replaceAll("([\"^&|<>()%!])", "^$1") + "\"";
    }

    private static String buildWindowsCommand(String executable, List<String> arguments) {
        List<String> parts = new ArrayList<>();
        parts.add(quoteWindowsCommandArgument(executable));
        for (String argument : arguments) parts.add(quoteWindowsCommandArgument(argument));
        return String.join(" ", parts);
    }

    private int runNpmInstall(String npmExecutable, boolean isWindows, String packageName) throws Exception {
        List<String> arguments = Arrays.asList("install", "-g", packageName);
        ProcessBuilder builder = isWindows
                ? new ProcessBuilder("cmd.exe", "/d", "/s", "/c", buildWindowsCommand(npmExecutable, arguments))
                : new ProcessBuilder(npmExecutable, "install", "-g", packageName);
        EverywhereConsole.log("Executing: " + npmExecutable + " " + String.join(" ", arguments));
        return runInstaller(builder);
    }

    private int runInstaller(ProcessBuilder builder) throws Exception {
        Process process = builder.redirectErrorStream(true).start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) EverywhereConsole.log(line);
        }
        return process.waitFor();
    }

    public void installHarness() {
        installHarness(null);
    }

    public void installHarness(File script) {
        if (!installationInProgress.compareAndSet(false, true)) return;
        setStatus(HarnessStatus.INSTALLING, null, null, null);

        Thread installer = new Thread(() -> {
            try {
                boolean isWindows = File.separatorChar == '\\';
                int exitCode;
                if (script != null) {
                    exitCode = runInstaller(new ProcessBuilder(isWindows ? "powershell.exe" : "pwsh",
                            "-NoProfile", "-NonInteractive", "-File", script.getPath()).directory(script.getParentFile()));
                } else {
                    String npmExecutable = findNpmExecutable();
                    if (runNpmInstall(npmExecutable, isWindows, "pnpm") != 0) {
                        EverywhereConsole.log("Warning: pnpm installation failed. Continuing...");
                    }
                    exitCode = runNpmInstall(npmExecutable, isWindows, "@everywhere-harness/ewh");
                }
                boolean available = exitCode == 0 && isDshAvailable(lastCustomDshPath);
                if (available) {
                    EverywhereConsole.log("Connect EveryWhere installed successfully.");
                    setStatus(HarnessStatus.STOPPED, null, null, null);
                } else {
                    String message = "Installation could not be verified. Run `npm install -g @everywhere-harness/ewh` in a terminal.";
                    EverywhereConsole.error(message);
                    setStatus(HarnessStatus.NOT_INSTALLED, null, null, message);
                }
                EverywhereConsole.show();
            } catch (Exception e) {
                String message = "Installation failed: " + e.getMessage()
                        + ". Run `npm install -g @everywhere-harness/ewh` in a terminal.";
                EverywhereConsole.error(message);
                setStatus(HarnessStatus.NOT_INSTALLED, null, null, message);
                EverywhereConsole.show();
            } finally {
                installationInProgress.set(false);
            }
        }, "Connect EveryWhere installer");
        installer.setDaemon(true);
        installer.start();
    }

    public static class RunningServiceInfo {
        public final int port;
        public final String url;

        public RunningServiceInfo(int port, String url) {
            this.port = port;
            this.url = url;
        }
    }

    private static String getSavedSessionFile() {
        String userHome = System.getProperty("user.home", "");
        File ewhFile = new File(userHome + File.separator + ".ewh" + File.separator + "last-session.json");
        if (ewhFile.exists()) return ewhFile.getAbsolutePath();
        return userHome + File.separator + ".dsh" + File.separator + "last-session.json";
    }

    private static void saveSession(String rawUrl, int port, String token) {
        try {
            String userHome = System.getProperty("user.home", "");
            File ewhDir = new File(userHome + File.separator + ".ewh");
            File dshDir = new File(userHome + File.separator + ".dsh");
            File file = (ewhDir.exists() || !dshDir.exists()) 
                    ? new File(ewhDir, "last-session.json") 
                    : new File(dshDir, "last-session.json");
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }
            String json = "{\n  \"rawUrl\": \"" + rawUrl + "\",\n  \"port\": " + port + ",\n  \"token\": \"" + (token != null ? token : "") + "\",\n  \"updatedAt\": " + System.currentTimeMillis() + "\n}";
            Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    private static String loadSavedUrl(int port) {
        try {
            String userHome = System.getProperty("user.home", "");
            for (String subDir : Arrays.asList(".ewh", ".dsh")) {
                File file = new File(userHome + File.separator + subDir + File.separator + "last-session.json");
                if (!file.exists()) continue;
                String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                Matcher mPort = Pattern.compile("\"port\"\\s*:\\s*" + port).matcher(content);
                if (mPort.find()) {
                    Matcher mUrl = Pattern.compile("\"rawUrl\"\\s*:\\s*\"([^\"]+)\"").matcher(content);
                    if (mUrl.find()) {
                        return mUrl.group(1).trim();
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static boolean probeDshPort(int port) {
        if (port <= 0) return false;
        try {
            URL u = new URL("http://127.0.0.1:" + port + "/");
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(800);
            conn.setReadTimeout(800);
            conn.setInstanceFollowRedirects(false);
            int code = conn.getResponseCode();
            if (code >= 200 && code < 400) {
                return true;
            }
            if (code == 401) {
                java.io.InputStream stream = conn.getErrorStream() != null ? conn.getErrorStream() : conn.getInputStream();
                if (stream != null) {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line).append("\n");
                        }
                        String body = sb.toString();
                        if (body.contains("authentication required") || body.toLowerCase().contains("dsh") || body.toLowerCase().contains("ewh")) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static RunningServiceInfo findRunningDsh(int targetPort) {
        List<Integer> candidatePorts = new ArrayList<>();
        if (targetPort > 0) candidatePorts.add(targetPort);
        if (!candidatePorts.contains(3080)) candidatePorts.add(3080);
        if (!candidatePorts.contains(3000)) candidatePorts.add(3000);

        for (int p : candidatePorts) {
            if (probeDshPort(p)) {
                String saved = loadSavedUrl(p);
                String url = (saved != null && !saved.isEmpty()) ? saved : ("http://127.0.0.1:" + p + "/");
                return new RunningServiceInfo(p, url);
            }
        }
        return null;
    }

    private String extractUrlFromLine(String text) {
        Matcher m1 = URL_DSH_REGEX.matcher(text);
        if (m1.find()) {
            return m1.group(1).trim();
        }
        Matcher m2 = URL_FALLBACK_REGEX.matcher(text);
        if (m2.find()) {
            return m2.group(1).trim();
        }
        return null;
    }

    public synchronized void start() {
        start(false);
    }

    public synchronized void start(final boolean isRetry) {
        if (status == HarnessStatus.RUNNING && activeUrl != null) {
            EverywhereConsole.log("Everywhere já está em execução: " + activeUrl);
            return;
        }

        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        final String customDshPath = store.getString(PreferenceConstants.P_CUSTOM_DSH_PATH);
        lastCustomDshPath = customDshPath;
        RunningServiceInfo existing = findRunningDsh(store.getInt(PreferenceConstants.P_PORT));
        if (existing != null) {
            EverywhereConsole.log("[EveryWhere Harness] Serviço já em execução detectado na porta " + existing.port + ". Utilizando instância aberta...");
            EverywhereConsole.log("[EveryWhere Harness] Backend ready at: " + existing.url);
            setStatus(HarnessStatus.RUNNING, existing.url, existing.port, null);
            return;
        }

        setStatus(HarnessStatus.STARTING, null, null, null);
        EverywhereConsole.log("Iniciando EveryWhere Harness runtime (tentativa " + (isRetry ? "2/recuperação" : "1") + ")...");

        final String executable = findDshExecutable(customDshPath);
        final String workingDir = resolveWorkspaceDirectory();
        String prof = store.getString(PreferenceConstants.P_PROFILE);
        final String profile = (prof == null || prof.trim().isEmpty()) ? "web" : prof.trim();
        final int targetPort = store.getInt(PreferenceConstants.P_PORT);
        final String apiKey = store.getString(PreferenceConstants.P_API_KEY);
        final String baseUrl = store.getString(PreferenceConstants.P_BASE_URL);

        final List<String> runtimeArguments = new ArrayList<>();
        runtimeArguments.add("--profile");
        runtimeArguments.add(profile);
        runtimeArguments.add("--no-open");
        if (targetPort > 0) {
            runtimeArguments.add("--port");
            runtimeArguments.add(String.valueOf(targetPort));
        }

        final List<String> cmdList = new ArrayList<>();
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        if (isWindows && (executable.toLowerCase().endsWith(".cmd") ||
                executable.toLowerCase().endsWith(".bat") ||
                "ewh".equalsIgnoreCase(executable) ||
                "ewh.cmd".equalsIgnoreCase(executable) ||
                "dsh".equalsIgnoreCase(executable) ||
                "dsh.cmd".equalsIgnoreCase(executable))) {
            cmdList.add("cmd.exe");
            cmdList.add("/d");
            cmdList.add("/s");
            cmdList.add("/c");
            cmdList.add(buildWindowsCommand(executable, runtimeArguments));
        } else {
            cmdList.add(executable);
            cmdList.addAll(runtimeArguments);
        }

        EverywhereConsole.log("Executável: " + executable);
        EverywhereConsole.log("Diretório de trabalho: " + workingDir);
        EverywhereConsole.log("Comando: " + String.join(" ", cmdList));

        Thread runnerThread = new Thread(() -> {
            try {
                boolean available = verifyVersion(executable);
                if (status != HarnessStatus.STARTING) return;
                if (!available) {
                    setStatus(HarnessStatus.NOT_INSTALLED, null, null, "Falha ao verificar ewh/dsh --version.");
                    return;
                }
                ProcessBuilder pb = new ProcessBuilder(cmdList);
                pb.directory(new File(workingDir));

                // Configurar variáveis de ambiente
                java.util.Map<String, String> env = pb.environment();
                if (apiKey != null && !apiKey.trim().isEmpty()) {
                    env.put("EVERYWHERE_API_KEY", apiKey.trim());
                    env.put("DEEPSEEK_API_KEY", apiKey.trim());
                }
                if (baseUrl != null && !baseUrl.trim().isEmpty()) {
                    env.put("EVERYWHERE_BASE_URL", baseUrl.trim());
                    env.put("DEEPSEEK_BASE_URL", baseUrl.trim());
                }

                // Expandir PATH para localizar Node.js / npm / pnpm
                String pathKey = env.containsKey("Path") ? "Path" : "PATH";
                String currentPath = env.getOrDefault(pathKey, "");
                String userHome = System.getProperty("user.home", "");
                List<String> extraDirs = new ArrayList<>();
                if (isWindows) {
                    String appData = System.getenv("APPDATA");
                    String localAppData = System.getenv("LOCALAPPDATA");
                    String progFiles = System.getenv("ProgramFiles");
                    if (appData != null) extraDirs.add(appData + "\\npm");
                    if (localAppData != null) extraDirs.add(localAppData + "\\npm");
                    if (progFiles != null) extraDirs.add(progFiles + "\\nodejs");
                    extraDirs.add(userHome + "\\.pnpm");
                } else {
                    extraDirs.add(userHome + "/.npm-global/bin");
                    extraDirs.add(userHome + "/.local/share/pnpm");
                    extraDirs.add(userHome + "/.local/bin");
                    extraDirs.add("/usr/local/bin");
                    extraDirs.add("/usr/bin");
                }
                StringBuilder sbPath = new StringBuilder();
                for (String ed : extraDirs) {
                    if (new File(ed).exists() && !currentPath.contains(ed)) {
                        sbPath.append(ed).append(File.pathSeparator);
                    }
                }
                sbPath.append(currentPath);
                env.put(pathKey, sbPath.toString());

                Process process = pb.start();
                currentProcess = process;
                final AtomicBoolean urlFound = new AtomicBoolean(false);

                // 1. Thread de leitura STDOUT
                Thread stdoutThread = new Thread(() -> {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            EverywhereConsole.log(line);
                            if (!urlFound.get()) {
                                String detected = extractUrlFromLine(line);
                                if (detected != null && urlFound.compareAndSet(false, true)) {
                                    int detectedPort = 3080;
                                    String token = "";
                                    try {
                                        URI uri = new URI(detected);
                                        if (uri.getPort() > 0) detectedPort = uri.getPort();
                                        String query = uri.getQuery();
                                        if (query != null) {
                                            for (String param : query.split("&")) {
                                                String[] pair = param.split("=");
                                                if (pair.length == 2 && "token".equals(pair[0])) {
                                                    token = pair[1];
                                                }
                                            }
                                        }
                                    } catch (Exception ignored) {}

                                    saveSession(detected, detectedPort, token);
                                    EverywhereConsole.log("[EveryWhere Harness] Backend ready at: " + detected);
                                    setStatus(HarnessStatus.RUNNING, detected, detectedPort, null);
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                });
                stdoutThread.setDaemon(true);
                stdoutThread.start();

                // 2. Thread de leitura STDERR
                Thread stderrThread = new Thread(() -> {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            EverywhereConsole.error(line);
                        }
                    } catch (Exception ignored) {}
                });
                stderrThread.setDaemon(true);
                stderrThread.start();

                // 3. Health check paralelo HTTP
                Thread healthThread = new Thread(() -> {
                    List<Integer> portsToCheck = new ArrayList<>();
                    if (targetPort > 0) portsToCheck.add(targetPort);
                    if (!portsToCheck.contains(3080)) portsToCheck.add(3080);
                    if (!portsToCheck.contains(3000)) portsToCheck.add(3000);

                    int attempts = 0;
                    while (!urlFound.get() && attempts < 35 && status == HarnessStatus.STARTING && process.isAlive()) {
                        try {
                            Thread.sleep(600);
                        } catch (InterruptedException e) {
                            break;
                        }
                        attempts++;
                        for (int p : portsToCheck) {
                            try {
                                URL u = new URL("http://127.0.0.1:" + p + "/");
                                HttpURLConnection conn = (HttpURLConnection) u.openConnection();
                                conn.setConnectTimeout(500);
                                conn.setReadTimeout(500);
                                conn.setInstanceFollowRedirects(false);
                                int code = conn.getResponseCode();
                                if ((code >= 200 && code < 400) || (code == 401 && probeDshPort(p))) {
                                    if (urlFound.compareAndSet(false, true)) {
                                        String saved = loadSavedUrl(p);
                                        String healthUrl = (saved != null && !saved.isEmpty()) ? saved : ("http://127.0.0.1:" + p + "/");
                                        EverywhereConsole.log("Health check ativo detectou serviço respondendo na porta " + p + " (HTTP " + code + ")");
                                        EverywhereConsole.log("[EveryWhere Harness] Backend ready at: " + healthUrl);
                                        setStatus(HarnessStatus.RUNNING, healthUrl, p, null);
                                        break;
                                    }
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                });
                healthThread.setDaemon(true);
                healthThread.start();

                int exitCode = process.waitFor();
                EverywhereConsole.log("Processo EveryWhere Harness finalizado com código " + exitCode + ".");

                if (!urlFound.get()) {
                    if (exitCode == 1) {
                        RunningServiceInfo running = findRunningDsh(targetPort);
                        if (running != null) {
                            EverywhereConsole.log("[EveryWhere Harness] Processo encerrou com código 1 pois EveryWhere Harness já está em execução na porta " + running.port + ". Utilizando instância aberta...");
                            EverywhereConsole.log("[EveryWhere Harness] Backend ready at: " + running.url);
                            setStatus(HarnessStatus.RUNNING, running.url, running.port, null);
                            return;
                        }

                        if (!isRetry) {
                            EverywhereConsole.log("Falha com código 1 (porta possivelmente ocupada). Limpando serviços órfãos e tentando reiniciar...");
                            stop(true);
                            try {
                                Thread.sleep(1000);
                            } catch (InterruptedException ignored) {}
                            start(true);
                            return;
                        }
                    }

                    String errMsg = "EveryWhere Harness encerrou prematuramente com código " + exitCode + ".";
                    setStatus(HarnessStatus.ERROR, null, null, errMsg);
                } else {
                    setStatus(HarnessStatus.STOPPED, null, null, null);
                }

            } catch (Exception e) {
                String errMsg = "Erro ao executar EveryWhere Harness: " + e.getMessage();
                EverywhereConsole.error(errMsg);
                setStatus(HarnessStatus.ERROR, null, null, errMsg);
            }
        }, "Everywhere-DshRunner");

        runnerThread.setDaemon(true);
        runnerThread.start();
    }

    public synchronized void stop() {
        stop(false);
    }

    public synchronized void stop(boolean silent) {
        if (!silent) {
            EverywhereConsole.log("Interrompendo EveryWhere Harness e limpando processos...");
        }

        if (currentProcess != null) {
            try {
                currentProcess.destroy();
                if (!currentProcess.waitFor(2, TimeUnit.SECONDS)) {
                    currentProcess.destroyForcibly();
                }
            } catch (Exception ignored) {}
            currentProcess = null;
        }

        killOrphanProcesses() ;
        setStatus(HarnessStatus.STOPPED, null, null, null);

        if (!silent) {
            EverywhereConsole.log("EveryWhere Harness interrompido com sucesso.");
        }
    }

    public void restart() {
        stop(true);
        try {
            Thread.sleep(1000);
        } catch (InterruptedException ignored) {}
        start(false);
    }

    private void killOrphanProcesses() {
        try {
            boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
            if (isWindows) {
                for (String proc : Arrays.asList("ewh.exe", "dsh.exe")) {
                    try {
                        Process p = new ProcessBuilder("taskkill.exe", "/F", "/IM", proc, "/T").start();
                        p.waitFor(2, TimeUnit.SECONDS);
                    } catch (Exception ignored) {}
                }

                List<Integer> ports = new ArrayList<>();
                if (activePort != null) ports.add(activePort);
                if (!ports.contains(3080)) ports.add(3080);
                if (!ports.contains(3000)) ports.add(3000);
                for (int port : ports) {
                    killWindowsPort(port);
                }
            } else {
                for (String proc : Arrays.asList("ewh", "dsh")) {
                    try {
                        Process p = new ProcessBuilder("pkill", "-f", proc).start();
                        p.waitFor(2, TimeUnit.SECONDS);
                    } catch (Exception ignored) {}
                }

                List<Integer> ports = new ArrayList<>();
                if (activePort != null) ports.add(activePort);
                if (!ports.contains(3080)) ports.add(3080);
                if (!ports.contains(3000)) ports.add(3000);
                for (int port : ports) {
                    try {
                        Process p = new ProcessBuilder("fuser", "-k", port + "/tcp").start();
                        p.waitFor(2, TimeUnit.SECONDS);
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
    }

    private void killWindowsPort(int port) {
        try {
            Process netstat = new ProcessBuilder("netstat.exe", "-ano").start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(netstat.getInputStream()))) {
                Pattern regex = Pattern.compile("(?:127\\.0\\.0\\.1|0\\.0\\.0\\.0):" + port + "\\s+.*LISTENING\\s+(\\d+)", Pattern.CASE_INSENSITIVE);
                String line;
                while ((line = reader.readLine()) != null) {
                    Matcher m = regex.matcher(line);
                    if (m.find()) {
                        String pid = m.group(1);
                        Process kill = new ProcessBuilder("taskkill.exe", "/PID", pid, "/T", "/F").start();
                        kill.waitFor(2, TimeUnit.SECONDS);
                    }
                }
            }
        } catch (Exception ignored) {}
    }
}
