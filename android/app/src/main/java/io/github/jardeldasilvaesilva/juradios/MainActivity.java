package io.github.jardeldasilvaesilva.juradios;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * Ju Rádios by Jardel (celular): WebView em tela cheia com o site/PWA
 * publicado. A página avisa via AndroidBridge o que está tocando; o
 * RadioService mantém notificação de mídia fixa (pausar/tocar/fechar)
 * e a reprodução continua em segundo plano / tela apagada.
 */
public class MainActivity extends Activity {
    static final String SITE_URL =
        "https://jardeldasilvaesilva-maker.github.io/ju-radios/";
    static MainActivity instance;
    private WebView web;

    public class Bridge {
        // wantPlaying é o desejo da pessoa (tocando ou reconectando), não o
        // som do instante: é ele que mantém serviço, wake lock e vigia vivos.
        @JavascriptInterface
        public void playing(String name, boolean wantPlaying) {
            runOnUiThread(() -> {
                if (name == null || name.isEmpty()) {
                    stopService(new Intent(MainActivity.this, RadioService.class));
                    return;
                }
                Intent i = new Intent(MainActivity.this, RadioService.class);
                i.setAction(RadioService.ACTION_UPDATE);
                i.putExtra("name", name);
                i.putExtra("playing", wantPlaying);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
            });
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        instance = this;
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.loadUrl(SITE_URL);
    }

    void js(String code) {
        if (web != null) web.evaluateJavascript(code, null);
    }

    @Override protected void onResume() {
        super.onResume();
        // Voltou para a tela: se a rádio caiu enquanto estava fora, reconecta já.
        js("window.__juRadioResume&&window.__juRadioResume()");
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed(); // não para a rádio: segue em segundo plano
    }

    @Override protected void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }
}
