package io.github.semperfoderis.familyassistant;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** One screen: a local page from the APK and a small bridge to Core. The app has no internet permission. */
public class MainActivity extends Activity {
    private static final int CONTACT = 2, SAVE = 3, OPEN = 4, CALENDAR = 5, VOICE = 6, CAMERA = 7, PICTURE = 8;
    private String receiptFor, heard;
    private WebView web;
    private Button lockButton;
    private boolean unlocked, prompting;
    private long leftAt;
    private byte[] toSave;
    private char[] pass;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        secureWindow();
        if (state != null) receiptFor = state.getString("receiptFor");
        else CaptureProvider.file(this).delete(); // a shot left over from a killed app
        getWindow().setStatusBarColor(0xff14182b);
        getWindow().setNavigationBarColor(0xff14182b);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(0xff14182b);
        web = new WebView(this);
        web.setBackgroundColor(0xff14182b);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setBlockNetworkLoads(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccess(false);
        s.setSaveFormData(false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true; // the page never navigates anywhere
            }

            @Override
            public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail detail) {
                // Without this the whole process dies, and the notification service with it.
                ((android.view.ViewGroup) v.getParent()).removeView(v);
                v.destroy();
                recreate();
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setVisibility(View.INVISIBLE);
        root.addView(web);
        lockButton = new Button(this);
        lockButton.setText(R.string.unlock);
        lockButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unlock();
            }
        });
        root.addView(lockButton, new FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER));
        setContentView(root);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("receiptFor", receiptFor); // the camera app may push this one out of memory
    }

    private Core core() throws Exception {
        return Vault.core(this);
    }

    private void secureWindow() {
        boolean allow = false;
        try {
            allow = core().setting("screenshots").equals("true");
        } catch (Exception ignored) {
        }
        if (allow) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (listenerOn()) android.service.notification.NotificationListenerService
                .requestRebind(new ComponentName(this, Listener.class));
        if (unlocked && android.os.SystemClock.elapsedRealtime() - leftAt > 30_000) unlocked = false;
        if (unlocked) show();
        else {
            web.setVisibility(View.INVISIBLE);
            lockButton.setVisibility(View.VISIBLE);
            unlock();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        leftAt = android.os.SystemClock.elapsedRealtime();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (unlocked) js("app.refresh()");
    }

    private void unlock() {
        if (prompting) return;
        KeyguardManager km = getSystemService(KeyguardManager.class);
        boolean off = false;
        try {
            off = core().setting("lock").equals("false");
        } catch (Exception ignored) {
        }
        if (off || !km.isDeviceSecure()) {
            show();
            return;
        }
        prompting = true;
        new BiometricPrompt.Builder(this).setTitle(getString(R.string.app_name)).setDeviceCredentialAllowed(true)
                .build().authenticate(new CancellationSignal(), getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                        prompting = false;
                        show();
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence message) {
                        prompting = false;
                    }
                });
    }

    private void show() {
        try {
            core();
        } catch (Exception e) {
            // The data can't be read (for example the key is gone). Never wipe without asking.
            new AlertDialog.Builder(this).setMessage(R.string.unreadable)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.wipe, (dialog, which) -> {
                        try {
                            Vault.wipe(MainActivity.this);
                            recreate();
                        } catch (Exception ignored) {
                        }
                    }).show();
            return;
        }
        unlocked = true;
        lockButton.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        js("window.app && app.refresh()");
        if (heard != null) {
            tell("voice", heard);
            heard = null;
        }
    }

    private void js(final String code) {
        web.evaluateJavascript(code, null);
    }

    private void tell(final String event, final Object value) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                js("app.native(" + JSONObject.quote(event) + "," + JSONObject.quote(String.valueOf(value)) + ")");
            }
        });
    }

    /** Called from the page. Each call returns {ok, state} or {ok:false, error}. */
    private class Bridge {
        @JavascriptInterface
        public String call(final String action, String json) {
            JSONObject out = new JSONObject();
            try {
                if (!unlocked) throw new IllegalStateException("locked");
                final JSONObject a = new JSONObject(json);
                if (action.startsWith("native:")) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                nativeAction(action.substring(7), a);
                            } catch (Exception e) {
                                tell("error", e.getMessage());
                            }
                        }
                    });
                } else if (action.equals("receiptImage")) {
                    out.put("result", new JSONObject().put("data", android.util.Base64.encodeToString(
                            Vault.readReceipt(MainActivity.this, a.getString("id")), android.util.Base64.NO_WRAP)));
                } else if (!action.equals("state")) {
                    JSONObject r = core().act(action, a);
                    out.put("result", r);
                    if (r.has("deleteEvent")) deleteEvent(r.getString("deleteEvent"));
                    if (r.has("deleteReceipt")) Vault.deleteReceipt(MainActivity.this, r.getString("deleteReceipt"));
                    boolean dated = action.equals("addTask") || action.equals("addDoc")
                            || action.equals("addDebt") || action.equals("editDebt") || action.equals("reopenDebt")
                            || (action.equals("task") && "accept".equals(a.optString("op")))
                            || (action.equals("settings") && a.has("calendar"));
                    if (action.equals("settings") || dated) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                secureWindow();
                                if (dated) syncCalendar();
                            }
                        });
                    }
                }
                JSONObject state = core().state();
                state.put("listener", listenerOn());
                state.put("version", getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
                state.put("secureDevice", getSystemService(KeyguardManager.class).isDeviceSecure());
                out.put("state", state).put("ok", true);
            } catch (Exception e) {
                try {
                    out.put("ok", false).put("error", String.valueOf(e.getMessage()));
                } catch (Exception ignored) {
                }
            }
            return out.toString();
        }
    }

    private boolean listenerOn() {
        String on = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return on != null && on.contains(new ComponentName(this, Listener.class).flattenToString());
    }

    private void nativeAction(String action, JSONObject a) throws Exception {
        switch (action) {
            case "apps": {
                PackageManager pm = getPackageManager();
                Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                TreeMap<String, String> apps = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (ResolveInfo r : pm.queryIntentActivities(main, 0)) {
                    String pkg = r.activityInfo.packageName;
                    if (!pkg.equals(getPackageName())) apps.put(r.loadLabel(pm) + "\u0000" + pkg, pkg);
                }
                JSONArray out = new JSONArray();
                for (java.util.Map.Entry<String, String> e : apps.entrySet())
                    out.put(new JSONObject().put("pkg", e.getValue())
                            .put("name", e.getKey().substring(0, e.getKey().indexOf('\u0000'))));
                tell("apps", out);
                break;
            }
            case "listener":
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                break;
            case "appInfo":
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null)));
                break;
            case "contact":
                // The system picker hands over one contact; the app needs no contacts permission.
                startActivityForResult(new Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI), CONTACT);
                break;
            case "download":
                toSave = core().exportJson().getBytes(StandardCharsets.UTF_8);
                create("family-assistant-my-data.json", "application/json");
                break;
            case "share":
                final String data = core().shareData();
                final char[] phrase = a.getString("pass").toCharArray();
                new Thread(() -> {
                    try {
                        final byte[] sealed = Sealed.seal(data, phrase);
                        runOnUiThread(() -> {
                            toSave = sealed;
                            create("family-assistant-shared.fam", "application/octet-stream");
                        });
                    } catch (Exception e) {
                        tell("error", e.getMessage());
                    }
                }).start();
                break;
            case "import":
                pass = a.getString("pass").toCharArray();
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN);
                break;
            case "voice":
                // The phone's own speech recognition window; this app gets back only the text.
                try {
                    startActivityForResult(new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, a.optString("lang", "ru-RU"))
                            .putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true), VOICE);
                } catch (android.content.ActivityNotFoundException e) {
                    tell("error", "voice");
                }
                break;
            case "receipt": {
                receiptFor = a.getString("uid");
                Intent i;
                if (a.optString("from").equals("camera")) {
                    CaptureProvider.file(this).delete();
                    i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                            .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, CaptureProvider.URI)
                            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    i.setClipData(android.content.ClipData.newRawUri("", CaptureProvider.URI));
                } else {
                    i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
                }
                try {
                    startActivityForResult(i, a.optString("from").equals("camera") ? CAMERA : PICTURE);
                } catch (android.content.ActivityNotFoundException e) {
                    tell("error", "camera");
                }
                break;
            }
            case "calendar":
                if (hasCalendar()) calendars();
                else askCalendar();
                break;
            case "wipe":
                new AlertDialog.Builder(this).setMessage(R.string.wipe_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.wipe, (dialog, which) -> {
                            try {
                                Vault.wipe(MainActivity.this);
                                recreate(); // drops everything typed into the page
                            } catch (Exception e) {
                                tell("error", e.getMessage());
                            }
                        }).show();
                break;
            default:
                throw new IllegalArgumentException(action);
        }
    }

    private void create(String name, String type) {
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(type).putExtra(Intent.EXTRA_TITLE, name), SAVE);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == CAMERA) {
            java.io.File shot = CaptureProvider.file(this);
            if (result == RESULT_OK && shot.length() > 0) attach(Uri.fromFile(shot), shot);
            else shot.delete();
            return;
        }
        if (request == VOICE) {
            java.util.ArrayList<String> said = result == RESULT_OK && data != null
                    ? data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS) : null;
            if (said != null && !said.isEmpty()) {
                if (unlocked) tell("voice", said.get(0));
                else heard = said.get(0);
            }
            return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) {
            toSave = null;
            pass = null;
            return;
        }
        Uri uri = data.getData();
        if ((request == SAVE && toSave == null) || (request == OPEN && pass == null)) {
            // The system stopped the app while the file window was open.
            if (request == SAVE) {
                try {
                    android.provider.DocumentsContract.deleteDocument(getContentResolver(), uri);
                } catch (Exception ignored) {
                }
            }
            tell("error", "retry");
            return;
        }
        if (request == PICTURE) {
            attach(uri, null);
            return;
        }
        try {
            if (request == CONTACT) {
                try (Cursor c = getContentResolver().query(uri,
                        new String[]{ContactsContract.Contacts.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) tell("contact", c.getString(0));
                }
            } else if (request == SAVE && toSave != null) {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    out.write(toSave);
                }
                toSave = null;
                tell("saved", "");
            } else if (request == OPEN && pass != null) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    byte[] chunk = new byte[8192];
                    for (int n; (n = in.read(chunk)) > 0; ) {
                        buffer.write(chunk, 0, n);
                        if (buffer.size() > 5_000_000) throw new IllegalArgumentException("file");
                    }
                }
                final byte[] file = buffer.toByteArray();
                final char[] phrase = pass;
                pass = null;
                new Thread(() -> {
                    try {
                        int changed = core().merge(Sealed.open(file, phrase));
                        Vault.keepReceipts(this, core().receiptIds());
                        tell("imported", changed);
                    } catch (Exception e) {
                        tell("error", e.getMessage());
                    }
                }).start();
            }
        } catch (Exception e) {
            pass = null;
            toSave = null;
            tell("error", e.getMessage());
        }
    }

    // ----- receipt photos -----

    /** Shrink, turn upright, encrypt, link to the expense. The unencrypted shot is removed. */
    private void attach(final Uri source, final java.io.File temporary) {
        final String uid = receiptFor;
        receiptFor = null;
        if (uid == null) {
            if (temporary != null) temporary.delete();
            return;
        }
        new Thread(() -> {
            try {
                byte[] random = new byte[12];
                new java.security.SecureRandom().nextBytes(random);
                StringBuilder id = new StringBuilder();
                for (byte b : random) id.append(String.format("%02x", b & 0xff));
                Vault.saveReceipt(this, id.toString(), shrink(source));
                try {
                    JSONObject r = core().act("setReceipt", new JSONObject().put("uid", uid).put("receipt", id.toString()));
                    if (r.has("deleteReceipt")) Vault.deleteReceipt(this, r.getString("deleteReceipt"));
                } catch (Exception e) {
                    Vault.deleteReceipt(this, id.toString());
                    throw e;
                }
                tell("receiptAdded", "");
            } catch (Exception e) {
                tell("error", "picture");
            } finally {
                if (temporary != null) temporary.delete();
            }
        }).start();
    }

    private byte[] shrink(Uri source) throws Exception {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(source)) {
            android.graphics.BitmapFactory.decodeStream(in, null, o);
        }
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 2000) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        android.graphics.Bitmap picture;
        try (InputStream in = getContentResolver().openInputStream(source)) {
            picture = android.graphics.BitmapFactory.decodeStream(in, null, o);
        }
        if (picture == null) throw new IllegalArgumentException("picture");
        int turn = 0;
        try (InputStream in = getContentResolver().openInputStream(source)) {
            int orientation = new android.media.ExifInterface(in)
                    .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
            turn = orientation == 6 ? 90 : orientation == 3 ? 180 : orientation == 8 ? 270 : 0;
        }
        if (turn != 0) {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postRotate(turn);
            picture = android.graphics.Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), picture.getHeight(), m, true);
        }
        int longest = Math.max(picture.getWidth(), picture.getHeight());
        if (longest > 2200) picture = android.graphics.Bitmap.createScaledBitmap(picture,
                picture.getWidth() * 2200 / longest, picture.getHeight() * 2200 / longest, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out);
        return out.toByteArray();
    }

    // ----- calendar (the phone's own calendar provider) -----

    private boolean hasCalendar() {
        return checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    private void askCalendar() {
        requestPermissions(new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR}, CALENDAR);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request != CALENDAR) return;
        if (hasCalendar()) {
            calendars();
            syncCalendar();
        } else tell("error", "calendar");
    }

    /** [id, "name (account)"] of the calendars events can be written to; the main ones first. */
    private List<String[]> writable() {
        List<String[]> out = new ArrayList<>();
        String[] columns = {CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE};
        try (Cursor c = getContentResolver().query(CalendarContract.Calendars.CONTENT_URI, columns,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=500", null,
                CalendarContract.Calendars.IS_PRIMARY + " DESC")) {
            while (c != null && c.moveToNext()) {
                boolean local = CalendarContract.ACCOUNT_TYPE_LOCAL.equals(c.getString(3));
                out.add(new String[]{c.getString(0), c.getString(1) + " (" + c.getString(2) + ")", local ? "1" : ""});
            }
        }
        return out;
    }

    private void calendars() {
        try {
            JSONArray out = new JSONArray();
            for (String[] c : writable())
                out.put(new JSONObject().put("id", c[0]).put("name", c[1]).put("local", c[2].equals("1")));
            tell("calendars", out);
        } catch (Exception e) {
            tell("error", "calendar");
        }
    }

    private void syncCalendar() {
        try {
            List<String[]> pending = core().pendingEvents();
            if (pending.isEmpty()) return;
            if (!hasCalendar()) {
                askCalendar();
                return;
            }
            String calendar = core().setting("calendar");
            if (calendar.isEmpty()) {
                tell("chooseCalendar", "");
                calendars();
                return;
            }
            for (String[] p : pending) {
                long start = java.time.LocalDate.parse(p[3]).toEpochDay() * 86_400_000L;
                ContentValues v = new ContentValues();
                v.put(CalendarContract.Events.CALENDAR_ID, Long.parseLong(calendar));
                v.put(CalendarContract.Events.TITLE, p[2]);
                v.put(CalendarContract.Events.DTSTART, start);
                v.put(CalendarContract.Events.DTEND, start + 86_400_000L);
                v.put(CalendarContract.Events.ALL_DAY, 1);
                v.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC");
                Uri uri = getContentResolver().insert(CalendarContract.Events.CONTENT_URI, v);
                if (uri != null) core().eventCreated(p[0], p[1], uri.getLastPathSegment());
            }
            tell("calendarAdded", pending.size());
        } catch (Exception e) {
            tell("error", "calendar");
        }
    }

    private void deleteEvent(String id) {
        if (!hasCalendar()) return;
        try {
            getContentResolver().delete(
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, Long.parseLong(id)), null, null);
        } catch (Exception ignored) {
        }
    }
}
