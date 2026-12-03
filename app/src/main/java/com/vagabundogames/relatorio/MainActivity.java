package com.vagabundogames.relatorio;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private Uri camUri;
    private final Map<Integer, Uri> picked = new ConcurrentHashMap<Integer, Uri>();
    private int pickSeq = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/pick/", new WebViewAssetLoader.PathHandler() {
                    @Override
                    public WebResourceResponse handle(String path) {
                        try {
                            Uri u = picked.get(Integer.parseInt(path.replace("/", "")));
                            if (u == null) return null;
                            InputStream in = getContentResolver().openInputStream(u);
                            return new WebResourceResponse("application/octet-stream", null, in);
                        } catch (Exception e) {
                            Log.e("Relatorio", "leitura do arquivo escolhido falhou", e);
                            return null;
                        }
                    }
                })
                .build();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }
        });
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                Log.w("RelatorioJS", cm.message() + " (linha " + cm.lineNumber() + ")");
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                try {
                    if (p.isCaptureEnabled()) {
                        File cd = new File(getCacheDir(), "cam");
                        cd.mkdirs();
                        File cf = new File(cd, "foto_" + System.currentTimeMillis() + ".jpg");
                        camUri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", cf);
                        Intent ci = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                        ci.putExtra(MediaStore.EXTRA_OUTPUT, camUri);
                        ci.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivityForResult(ci, 2);
                    } else {
                        startActivityForResult(p.createIntent(), 1);
                    }
                } catch (Exception e) {
                    chooser = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 3 || req == 4) {
            if (res == RESULT_OK && data != null) handlePicked(req, data);
            return;
        }
        if (chooser != null && (req == 1 || req == 2)) {
            Uri[] r = null;
            if (req == 1) r = WebChromeClient.FileChooserParams.parseResult(res, data);
            else if (res == RESULT_OK && camUri != null) r = new Uri[]{camUri};
            final ValueCallback<Uri[]> cb = chooser;
            final Uri[] sel = r;
            chooser = null;
            if (sel == null || sel.length == 0) {
                cb.onReceiveValue(sel);
                return;
            }
            new Thread(new Runnable() {
                public void run() {
                    final Uri[] out = new Uri[sel.length];
                    for (int i = 0; i < sel.length; i++) out[i] = conv(sel[i]);
                    runOnUiThread(new Runnable() { public void run() { cb.onReceiveValue(out); } });
                }
            }).start();
        }
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.goBack?window.goBack():false", new ValueCallback<String>() {
            public void onReceiveValue(String v) {
                if (!"true".equals(v)) MainActivity.super.onBackPressed();
            }
        });
    }

    // Converte a foto escolhida para JPEG (max 1200 px, orientacao EXIF aplicada).
    // Se algo falhar, devolve a foto original e o JavaScript tenta os outros metodos.
    private Uri conv(Uri u) {
        try {
            ContentResolver cr = getContentResolver();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = cr.openInputStream(u);
            BitmapFactory.decodeStream(in, null, o);
            in.close();
            if (o.outWidth <= 0 || o.outHeight <= 0) return u;
            int ss = 1;
            while (Math.max(o.outWidth, o.outHeight) / (ss * 2) >= 1200) ss *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = ss;
            in = cr.openInputStream(u);
            Bitmap b = BitmapFactory.decodeStream(in, null, d);
            in.close();
            if (b == null) return u;
            int ori = 1;
            try {
                in = cr.openInputStream(u);
                ori = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                in.close();
            } catch (Exception e) {
                Log.w("Relatorio", "EXIF indisponivel", e);
            }
            Matrix m = new Matrix();
            switch (ori) {
                case 2: m.postScale(-1, 1); break;
                case 3: m.postRotate(180); break;
                case 4: m.postScale(1, -1); break;
                case 5: m.postRotate(90); m.postScale(-1, 1); break;
                case 6: m.postRotate(90); break;
                case 7: m.postRotate(-90); m.postScale(-1, 1); break;
                case 8: m.postRotate(-90); break;
                default: break;
            }
            float sc = Math.min(1f, 1200f / Math.max(b.getWidth(), b.getHeight()));
            if (sc < 1f) m.postScale(sc, sc);
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            File dir = new File(getCacheDir(), "cam");
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null) for (File x : old) if (System.currentTimeMillis() - x.lastModified() > 3600000L) x.delete();
            File f = new File(dir, "sel_" + System.nanoTime() + ".jpg");
            FileOutputStream os = new FileOutputStream(f);
            r.compress(Bitmap.CompressFormat.JPEG, 85, os);
            os.close();
            if (r != b) b.recycle();
            r.recycle();
            return FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
        } catch (Throwable t) {
            Log.e("Relatorio", "conversao nativa falhou, usando original", t);
            return u;
        }
    }

    // Lista os arquivos escolhidos (varios de uma vez ou uma pasta inteira) e avisa o JavaScript.
    private void handlePicked(final int req, final Intent data) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    picked.clear();
                    JSONArray arr = new JSONArray();
                    if (req == 3) {
                        ClipData cd = data.getClipData();
                        if (cd != null) {
                            for (int k = 0; k < cd.getItemCount(); k++) addPicked(arr, cd.getItemAt(k).getUri());
                        } else if (data.getData() != null) {
                            addPicked(arr, data.getData());
                        }
                    } else {
                        Uri tree = data.getData();
                        walk(tree, DocumentsContract.getTreeDocumentId(tree), arr, 0);
                    }
                    final String js = "window.onNativeFiles&&window.onNativeFiles(" + arr.toString() + ")";
                    runOnUiThread(new Runnable() { public void run() { web.evaluateJavascript(js, null); } });
                } catch (Throwable t) {
                    Log.e("Relatorio", "listagem dos arquivos falhou", t);
                    toast("Nao foi possivel listar os arquivos escolhidos.");
                }
            }
        }).start();
    }

    private void addPicked(JSONArray arr, Uri u) throws Exception {
        String name = null;
        long size = -1;
        Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
        try {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } finally {
            if (c != null) c.close();
        }
        if (name == null) name = String.valueOf(u.getLastPathSegment());
        int id = ++pickSeq;
        picked.put(id, u);
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("size", size);
        arr.put(o);
    }

    private void walk(Uri tree, String docId, JSONArray arr, int depth) throws Exception {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        Cursor c = getContentResolver().query(kids, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE}, null, null, null);
        if (c == null) return;
        ArrayList<String> dirs = new ArrayList<String>();
        try {
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (depth < 3) dirs.add(id);
                } else if (name != null && name.toLowerCase().endsWith(".xlsx") && !name.startsWith("~$") && arr.length() < 500) {
                    int n = ++pickSeq;
                    picked.put(n, DocumentsContract.buildDocumentUriUsingTree(tree, id));
                    JSONObject o = new JSONObject();
                    o.put("id", n);
                    o.put("name", name);
                    o.put("size", c.isNull(3) ? -1 : c.getLong(3));
                    arr.put(o);
                }
            }
        } finally {
            c.close();
        }
        for (String d : dirs) walk(tree, d, arr, depth + 1);
    }

    private void toast(final String t) {
        runOnUiThread(new Runnable() { public void run() { Toast.makeText(MainActivity.this, t, Toast.LENGTH_LONG).show(); } });
    }

    private class Bridge {
        @JavascriptInterface
        public void pickFiles() {
            runOnUiThread(new Runnable() {
                public void run() {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{XLSX, "application/vnd.ms-excel", "application/octet-stream"});
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    try {
                        startActivityForResult(i, 3);
                    } catch (Exception e) {
                        toast("Nao foi possivel abrir a selecao de arquivos.");
                    }
                }
            });
        }

        @JavascriptInterface
        public void pickFolder() {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 4);
                    } catch (Exception e) {
                        toast("Nao foi possivel abrir a selecao de pasta.");
                    }
                }
            });
        }

        @JavascriptInterface
        public void saveFile(String name, String b64) {
            try {
                byte[] d = Base64.decode(b64, Base64.DEFAULT);
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, new File(name).getName());
                v.put(MediaStore.Downloads.MIME_TYPE, XLSX);
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Relat\u00f3rio");
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                OutputStream o = getContentResolver().openOutputStream(u);
                o.write(d);
                o.close();
                toast("Salvo em Downloads/Relat\u00f3rio: " + name);
            } catch (Exception e) {
                toast("Erro ao salvar: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void shareFiles(String json) {
            try {
                JSONArray a = new JSONArray(json);
                File dir = new File(getCacheDir(), "shared");
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File o : old) o.delete();
                final ArrayList<Uri> uris = new ArrayList<Uri>();
                for (int k = 0; k < a.length(); k++) {
                    JSONObject o = a.getJSONObject(k);
                    String base = new File(o.getString("name")).getName();
                    File f = new File(dir, base);
                    int n = 1;
                    while (f.exists()) f = new File(dir, (n++) + "_" + base);
                    FileOutputStream os = new FileOutputStream(f);
                    os.write(Base64.decode(o.getString("b64"), Base64.DEFAULT));
                    os.close();
                    uris.add(FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f));
                }
                final Intent i = new Intent(uris.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND);
                i.setType(XLSX);
                if (uris.size() > 1) i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                else i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(new Runnable() { public void run() { startActivity(Intent.createChooser(i, "Compartilhar")); } });
            } catch (Exception e) {
                toast("Erro ao compartilhar: " + e.getMessage());
            }
        }
    }
}
