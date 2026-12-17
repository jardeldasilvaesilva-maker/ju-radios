package io.github.jardeldasilvaesilva.juradios;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Atualização de um toque: avisa quando há versão nova, baixa o APK e
 * abre o instalador do Android. NÃO é silenciosa: fora da Play Store o
 * Android sempre pede a confirmação da pessoa para instalar.
 * Dados do app ficam (instalação por cima, mesma assinatura).
 */
public class ApkUpdater {
    public interface Progress { void on(int pct, String state); }

    private static boolean dialogShowing;
    private static boolean downloading;
    private static int dismissedCode;
    private static long lastCheck;
    private static String pendingUrl; // aguardando autorização de instalar

    // getLongVersionCode só existe do Android 9 (API 28); celular é API 24+.
    private static long longVersion(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28
                ? info.getLongVersionCode() : info.versionCode;
    }
    public static int versionCode(Activity a) {
        try {
            return (int) longVersion(a.getPackageManager()
                    .getPackageInfo(a.getPackageName(), 0));
        } catch (Exception e) { return 0; }
    }
    /** Voltou da autorização de instalar: continua sozinho (celular e relógio). */
    public static boolean resumePending(Activity a, Progress cb) {
        if (pendingUrl == null || !canInstall(a) || downloading) return false;
        String url = pendingUrl; pendingUrl = null;
        downloadAndInstall(a, url, cb != null ? cb : toastProgress(a));
        return true;
    }
    private static boolean allowedHost(String host) {
        return "jardeldasilvaesilva-maker.github.io".equals(host)
                || "github.com".equals(host)
                || "objects.githubusercontent.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host);
    }

    private static boolean canInstall(Activity a) {
        return Build.VERSION.SDK_INT < 26
                || a.getPackageManager().canRequestPackageInstalls();
    }

    /** Relógio: consulta version.json e mostra o diálogo de nova versão. */
    public static void checkAndPrompt(Activity a, String versionUrl, String field,
                                      String apkUrl, String app) {
        // Voltou da tela de autorização: continua sozinho, sem novo toque.
        if (resumePending(a, null)) return;
        long now = System.currentTimeMillis();
        if (dialogShowing || downloading || now - lastCheck < 30000) return;
        lastCheck = now;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection)
                        new URL(versionUrl + "?t=" + now).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                c.setUseCaches(false);
                if (c.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                byte[] buf = new byte[4096]; int n;
                try (InputStream in = c.getInputStream()) {
                    while ((n = in.read(buf)) > 0)
                        sb.append(new String(buf, 0, n, "UTF-8"));
                }
                Matcher m = Pattern.compile(
                        "\"" + field + "\"\\s*:\\s*(\\d+)").matcher(sb);
                if (!m.find()) return;
                int remote = Integer.parseInt(m.group(1));
                if (remote <= versionCode(a) || remote == dismissedCode) return;
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed() || dialogShowing) return;
                    dialogShowing = true;
                    new AlertDialog.Builder(a)
                        .setTitle("Nova versão do " + app)
                        .setMessage("Toque em Atualizar: baixa e abre o instalador. "
                                + "Você confirma a instalação e seus dados ficam.")
                        .setPositiveButton("Atualizar", (d, w) ->
                                downloadAndInstall(a, apkUrl, toastProgress(a)))
                        .setNegativeButton("Depois", (d, w) -> dismissedCode = remote)
                        .setOnDismissListener(d -> dialogShowing = false)
                        .show();
                });
            } catch (Exception ignored) { /* sem internet: tenta na próxima abertura */ }
        }).start();
    }

    private static Progress toastProgress(Activity a) {
        return (pct, st) -> {
            if ("downloading".equals(st) && pct >= 0 && pct % 25 == 0)
                a.runOnUiThread(() -> Toast.makeText(a,
                        "Baixando atualização " + pct + "%", Toast.LENGTH_SHORT).show());
        };
    }

    /** Celular (via ponte JS) e relógio: baixa, confere e abre o instalador. */
    public static synchronized void downloadAndInstall(Activity a, String url, Progress cb) {
        if (downloading) return;
        downloading = true;
        new Thread(() -> {
            try {
                URL u = new URL(url);
                String host = u.getHost();
                if (!"https".equals(u.getProtocol()) || !allowedHost(host))
                    throw new Exception("endereço não permitido");
                if (!canInstall(a)) {
                    pendingUrl = url;
                    a.runOnUiThread(() -> {
                        Toast.makeText(a, "Autorize instalar apps deste app "
                                + "e volte: a atualização continua sozinha.",
                                Toast.LENGTH_LONG).show();
                        try {
                            a.startActivity(new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName())));
                        } catch (Exception ignored) {}
                    });
                    if (cb != null) cb.on(-1, "permission");
                    return;
                }
                File dir = new File(a.getCacheDir(), "updates");
                dir.mkdirs();
                File apk = new File(dir, "update.apk");
                HttpURLConnection c = null;
                for (int hop = 0; hop < 6; hop++) {
                    c = (HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(15000); c.setReadTimeout(30000);
                    c.setInstanceFollowRedirects(false);
                    int code = c.getResponseCode();
                    if (code == 200) break;
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    if (loc == null || (code != 301 && code != 302 && code != 303
                            && code != 307 && code != 308))
                        throw new Exception("download falhou (" + code + ")");
                    u = new URL(u, loc);
                    if (!"https".equals(u.getProtocol()) || !allowedHost(u.getHost()))
                        throw new Exception("endereço não permitido");
                    c = null;
                }
                if (c == null) throw new Exception("download falhou (redirecionamentos)");
                long total = c.getContentLengthLong(), done = 0;
                int last = -1;
                try (InputStream in = c.getInputStream();
                     OutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n); done += n;
                        int pct = total > 0 ? (int) (done * 100 / total) : -1;
                        if (cb != null && pct != last) { last = pct; cb.on(pct, "downloading"); }
                    }
                }
                if (total > 0 && done != total) {
                    apk.delete();
                    throw new Exception("download incompleto");
                }
                // Confere o arquivo: tem que ser este app, versão maior.
                PackageInfo info = a.getPackageManager()
                        .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                if (apk.length() < 100000 || info == null
                        || !a.getPackageName().equals(info.packageName)
                        || longVersion(info) <= versionCode(a)) {
                    apk.delete();
                    throw new Exception("arquivo de atualização inválido");
                }
                Uri uri = FileProvider.getUriForFile(
                        a, a.getPackageName() + ".fileprovider", apk);
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                a.runOnUiThread(() -> {
                    try { a.startActivity(i); }
                    catch (Exception e) {
                        Toast.makeText(a, "Não consegui abrir o instalador",
                                Toast.LENGTH_LONG).show();
                    }
                });
                if (cb != null) cb.on(100, "installing");
            } catch (Exception e) {
                if (cb != null) cb.on(-1, "error");
                a.runOnUiThread(() -> Toast.makeText(a,
                        "Atualização não baixou. Tente de novo com internet boa.",
                        Toast.LENGTH_LONG).show());
            } finally {
                downloading = false;
            }
        }).start();
    }
}
