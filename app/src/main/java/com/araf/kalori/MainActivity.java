package com.araf.kalori;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public class MainActivity extends Activity {

    private WebView web;
    private SpeechRecognizer recognizer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0F1316"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                web.evaluateJavascript(code, null);
            }
        });
    }

    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 7) {
            boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            js("window.__onSpeechState && window.__onSpeechState('" + (ok ? "perm_ok" : "perm_denied") + "')");
        }
    }

    private void startRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("window.__onSpeechState && window.__onSpeechState('unavailable')");
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    js("window.__onSpeechState && window.__onSpeechState('listening')");
                }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {
                    js("window.__onRms && window.__onRms(" + rmsdB + ")");
                }
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onError(int error) {
                    js("window.__onSpeechState && window.__onSpeechState('idle')");
                }
                @Override public void onResults(Bundle results) {
                    ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) {
                        js("window.__onSpeech && window.__onSpeech(" + JSONObject.quote(list.get(0)) + ",true)");
                    }
                    js("window.__onSpeechState && window.__onSpeechState('idle')");
                }
                @Override public void onPartialResults(Bundle partialResults) {
                    ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) {
                        js("window.__onSpeech && window.__onSpeech(" + JSONObject.quote(list.get(0)) + ",false)");
                    }
                }
                @Override public void onEvent(int eventType, Bundle params) {}
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        recognizer.startListening(i);
    }

    private class Bridge {

        @JavascriptInterface
        public void startListening() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
                        return;
                    }
                    startRecognizer();
                }
            });
        }

        @JavascriptInterface
        public void stopListening() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (recognizer != null) recognizer.stopListening();
                }
            });
        }

        // Anthropic Messages API cagrisi (CORS sorunu olmasin diye Java tarafinda yapilir)
        @JavascriptInterface
        public void callClaude(final int id, final String body, final String apiKey) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    boolean ok = false;
                    HttpURLConnection c = null;
                    try {
                        URL u = new URL("https://api.anthropic.com/v1/messages");
                        c = (HttpURLConnection) u.openConnection();
                        c.setRequestMethod("POST");
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(120000);
                        c.setDoOutput(true);
                        c.setRequestProperty("content-type", "application/json");
                        c.setRequestProperty("x-api-key", apiKey);
                        c.setRequestProperty("anthropic-version", "2023-06-01");
                        OutputStream os = c.getOutputStream();
                        os.write(body.getBytes(StandardCharsets.UTF_8));
                        os.close();
                        int code = c.getResponseCode();
                        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                        StringBuilder sb = new StringBuilder();
                        if (is != null) {
                            BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                            String line;
                            while ((line = br.readLine()) != null) sb.append(line).append('\n');
                            br.close();
                        }
                        String raw = sb.toString();
                        if (code >= 400) {
                            String msg = raw;
                            try {
                                JSONObject e = new JSONObject(raw).optJSONObject("error");
                                if (e != null) msg = e.optString("message", raw);
                            } catch (Exception ignored) {}
                            text = "HTTP " + code + ": " + msg;
                        } else {
                            JSONObject r = new JSONObject(raw);
                            JSONArray content = r.optJSONArray("content");
                            StringBuilder out = new StringBuilder();
                            if (content != null) {
                                for (int k = 0; k < content.length(); k++) {
                                    JSONObject b = content.getJSONObject(k);
                                    if ("text".equals(b.optString("type"))) out.append(b.optString("text"));
                                }
                            }
                            text = out.toString();
                            ok = true;
                        }
                    } catch (Exception e) {
                        text = "Baglanti hatasi (" + e.getClass().getSimpleName() + "): " + e.getMessage();
                    } finally {
                        if (c != null) c.disconnect();
                    }
                    js("window.__onClaude(" + id + "," + ok + "," + JSONObject.quote(text) + ")");
                }
            }).start();
        }

        // Google Gemini (ucretsiz katman) cagrisi
        @JavascriptInterface
        public void callGemini(final int id, final String body, final String apiKey, final String model) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String text;
                    boolean ok = false;
                    HttpURLConnection c = null;
                    try {
                        URL u = new URL("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent");
                        c = (HttpURLConnection) u.openConnection();
                        c.setRequestMethod("POST");
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(120000);
                        c.setDoOutput(true);
                        c.setRequestProperty("content-type", "application/json");
                        c.setRequestProperty("x-goog-api-key", apiKey);
                        OutputStream os = c.getOutputStream();
                        os.write(body.getBytes(StandardCharsets.UTF_8));
                        os.close();
                        int code = c.getResponseCode();
                        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                        StringBuilder sb = new StringBuilder();
                        if (is != null) {
                            BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                            String line;
                            while ((line = br.readLine()) != null) sb.append(line).append('\n');
                            br.close();
                        }
                        String raw = sb.toString();
                        if (code >= 400) {
                            String msg = raw;
                            try {
                                JSONObject e = new JSONObject(raw).optJSONObject("error");
                                if (e != null) msg = e.optString("message", raw);
                            } catch (Exception ignored) {}
                            text = "HTTP " + code + ": " + msg;
                        } else {
                            JSONObject r = new JSONObject(raw);
                            JSONArray cands = r.optJSONArray("candidates");
                            StringBuilder out = new StringBuilder();
                            if (cands != null && cands.length() > 0) {
                                JSONObject content = cands.getJSONObject(0).optJSONObject("content");
                                JSONArray parts = content == null ? null : content.optJSONArray("parts");
                                if (parts != null) {
                                    for (int k = 0; k < parts.length(); k++) {
                                        out.append(parts.getJSONObject(k).optString("text", ""));
                                    }
                                }
                            }
                            text = out.toString();
                            if (text.length() == 0) {
                                text = "Bos cevap geldi, tekrar dene.";
                            } else {
                                ok = true;
                            }
                        }
                    } catch (Exception e) {
                        text = "Baglanti hatasi (" + e.getClass().getSimpleName() + "): " + e.getMessage();
                    } finally {
                        if (c != null) c.disconnect();
                    }
                    js("window.__onClaude(" + id + "," + ok + "," + JSONObject.quote(text) + ")");
                }
            }).start();
        }
    }
}
