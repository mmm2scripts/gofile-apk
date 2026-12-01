package org.gofiletools.gofileimages;

import android.app.Activity;
import android.os.Bundle;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

public final class MainActivity extends Activity {
    private EditText link, password, token;
    private Button start;
    private TextView log;
    private ProgressBar progress;
    private ScrollView scroll;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9]+");
    private static final Pattern IMAGE = Pattern.compile("(?i).*\\.(jpg|jpeg|png|gif|bmp|webp|tiff?|heic|heif|avif)$");
    private static final String API = "https://api.gofile.io";
    private static final String UA = "Mozilla/5.0";
    private static final String VERSION = "3.0";
    private static final int INK = 0xff14283e, BLUE = 0xff1267d4, MUTED = 0xff496078;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        root.setBackgroundColor(0xfff2f6fc);
        root.setPadding(pad,pad,pad,pad);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            root.setPadding(pad + insets.getSystemWindowInsetLeft(), pad + insets.getSystemWindowInsetTop(),
                pad + insets.getSystemWindowInsetRight(), pad + insets.getSystemWindowInsetBottom());
            return insets;
        });
        TextView title = new TextView(this);
        title.setText("GoFile Images  /  v" + VERSION); title.setTextSize(26); title.setTextColor(INK); title.setTypeface(null,1);
        root.addView(title);
        TextView desc = new TextView(this);
        desc.setText("Save images from shared folders you can access. Leave the token blank for guest mode."); desc.setTextColor(MUTED); desc.setPadding(0,8,0,16);
        root.addView(desc);
        link = field("GoFile link or folder ID", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        password = field("Folder password (if required)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token = field("Your GoFile account token (optional)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(link); root.addView(password); root.addView(token);
        start = new Button(this); start.setText("Download images"); start.setAllCaps(false);
        start.setTextColor(0xffffffff); start.setBackgroundTintList(ColorStateList.valueOf(BLUE)); root.addView(start);
        Button browser = new Button(this); browser.setText("Open in browser"); browser.setAllCaps(false);
        browser.setTextColor(INK); browser.setBackgroundTintList(ColorStateList.valueOf(0xffdce7f6)); root.addView(browser);
        browser.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://gofile.io/d/" + parseId(link.getText().toString().trim())))); }
            catch(Exception e) { note("Enter a valid link and check that a browser is installed."); }
        });
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); progress.setProgressTintList(ColorStateList.valueOf(BLUE)); root.addView(progress);
        TextView heading = new TextView(this); heading.setText("Download activity"); heading.setTextColor(INK); heading.setTypeface(null,1); heading.setPadding(0,16,0,8); root.addView(heading);
        scroll = new ScrollView(this); log = new TextView(this); log.setTextIsSelectable(true);
        log.setText("Ready. Version " + VERSION); log.setTextColor(INK); log.setTextSize(13); log.setPadding(14,14,14,14); GradientDrawable card = new GradientDrawable(); card.setColor(0xffffffff); card.setCornerRadius(18); scroll.setBackground(card); scroll.addView(log);
        root.addView(scroll, new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        start.setOnClickListener(v -> begin());
    }
    private EditText field(String hint, int type) {
        EditText e = new EditText(this); e.setSingleLine(true); e.setHint(hint); e.setInputType(type); e.setTextColor(INK); e.setHintTextColor(MUTED); e.setTextSize(15); return e;
    }
    private void note(String s) {
        runOnUiThread(() -> { log.append("\n" + s); scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN)); });
    }
    private void pct(int value) { runOnUiThread(() -> progress.setProgress(value)); }
    private void begin() {
        final String cid;
        try { cid = parseId(link.getText().toString().trim()); }
        catch (Exception e) { note("Enter a valid GoFile folder link or ID."); return; }
        final String pass = password.getText().toString();
        final String raw = token.getText().toString().trim();
        final String supplied = raw.regionMatches(true,0,"Bearer ",0,7) ? raw.substring(7).trim() : raw;
        start.setEnabled(false); log.setText("GoFile Images v" + VERSION + "\nConnecting..."); progress.setProgress(0);
        worker.execute(() -> {
            try {
                boolean guest = supplied.isEmpty();
                note(guest ? "Starting guest session..." : "Using supplied account token...");
                String auth = guest ? guestToken() : supplied;
                note("Session ready. Listing folder...");
                List<Item> files = new ArrayList<>();
                collect(cid,auth,pass,"",new HashSet<>(),files,0,guest);
                note("Found " + files.size() + " images.");
                int ok=0, bad=0;
                for (int i=0;i<files.size();i++) {
                    Item item=files.get(i); note("["+(i+1)+"/"+files.size()+"] "+item.name);
                    try { save(item,cid,auth); ok++; } catch(ServiceError e) { bad++; note(e.getMessage()); if(e.getMessage().contains("HTTP 401") || e.getMessage().contains("HTTP 403")) break; } catch(Exception e) { bad++; note("Could not save image ("+e.getClass().getSimpleName()+")."); }
                    pct((i+1)*100/files.size());
                }
                note("Finished: "+ok+" saved, "+bad+" failed.");
                if(ok>0) note("Saved in Pictures/GoFile/"+cid);
            } catch(Exception e) { note("Download stopped: "+(e instanceof ServiceError ? e.getMessage() : "Network or storage error. Check your connection and try again.")); }
            finally { runOnUiThread(() -> start.setEnabled(true)); }
        });
    }
    static String parseId(String input) throws Exception {
        if(ID.matcher(input).matches()) return input;
        URI u = new URI(input);
        if(!"https".equalsIgnoreCase(u.getScheme()) || !("gofile.io".equalsIgnoreCase(u.getHost()) || "www.gofile.io".equalsIgnoreCase(u.getHost()))) throw new IOException();
        String[] path=u.getPath().split("/");
        if(path.length<3 || !"d".equals(path[1]) || !ID.matcher(path[2]).matches()) throw new IOException();
        return path[2];
    }
    private static String safeName(String s) {
        s=s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return s.isEmpty() || s.equals(".") || s.equals("..") ? "image" : s;
    }
    private static boolean trusted(URL u) {
        String h=u.getHost().toLowerCase(Locale.ROOT);
        return "https".equalsIgnoreCase(u.getProtocol()) && (h.equals("gofile.io") || h.endsWith(".gofile.io")) && u.getUserInfo()==null;
    }
    private static HttpURLConnection open(String url, String auth, boolean post, boolean guest, boolean file, String stage) throws Exception {
        URL current=new URL(url);
        for(int redirects=0;redirects<5;redirects++) {
            if(!trusted(current)) throw new ServiceError("Unexpected download host.");
            HttpURLConnection c=(HttpURLConnection)current.openConnection();
            c.setConnectTimeout(30000); c.setReadTimeout(60000); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent",UA);
            c.setRequestProperty("Accept","*/*");
            if(!auth.isEmpty() && !file && "api.gofile.io".equalsIgnoreCase(current.getHost())) {
                c.setRequestProperty("Authorization","Bearer "+auth);
                if(guest) {
                    c.setRequestProperty("X-Website-Token",hash(UA+"::en-US::"+auth+"::"+(System.currentTimeMillis()/14400000L)+"::12af056dacea0b"));
                    c.setRequestProperty("X-BL","en-US");
                    c.setRequestProperty("Origin","https://gofile.io");
                    c.setRequestProperty("Referer","https://gofile.io/");
                }
            }
            if(file && !auth.isEmpty()) c.setRequestProperty("Cookie","accountToken="+auth);
            if(post) {
                c.setRequestMethod("POST"); c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=c.getOutputStream()){out.write("{}".getBytes(StandardCharsets.UTF_8));}
            }
            int code=c.getResponseCode();
            if(code>=300 && code<400) {
                String location=c.getHeaderField("Location"); c.disconnect();
                if(post || location==null) throw new ServiceError("Unexpected redirect.");
                current=new URL(current,location); continue;
            }
            if(code<200 || code>=300) { c.disconnect(); throw new ServiceError(stage + ": HTTP "+code+". If access is denied, use the browser or an authorized account."); }
            return c;
        }
        throw new ServiceError("Too many redirects.");
    }
    private static JSONObject json(String url, String auth, boolean post, boolean guest, String stage) throws Exception {
        HttpURLConnection c=open(url,auth,post,guest,false,stage);
        try(InputStream in=c.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[8192]; int n;
            while((n=in.read(buf))!=-1) { out.write(buf,0,n); if(out.size()>16*1024*1024) throw new IOException("Response too large"); }
            JSONObject obj=new JSONObject(out.toString("UTF-8"));
            String status=obj.optString("status");
            if(!"ok".equals(status)) {
                if(status.toLowerCase(Locale.ROOT).contains("password")) throw new ServiceError("Folder password required or incorrect.");
                if(status.toLowerCase(Locale.ROOT).contains("premium")) throw new ServiceError("This folder requires authorized account access.");
                throw new ServiceError("GoFile API did not grant access: "+status);
            }
            return obj.getJSONObject("data");
        } finally { c.disconnect(); }
    }
    private static String guestToken() throws Exception { return json(API+"/accounts","",true,false,"Guest session").getString("token"); }
    private static String hash(String s) throws Exception {
        StringBuilder b=new StringBuilder();
        for(byte x:MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) b.append(String.format(Locale.ROOT,"%02x",x&255));
        return b.toString();
    }
    private static final class ServiceError extends IOException { ServiceError(String s){super(s);} }
    private static final class Item {
        final String name,url,folder,mime;
        Item(String n,String u,String f,String m){name=n;url=u;folder=f;mime=m;}
    }
    private void collect(String cid,String auth,String pass,String folder,Set<String> seen,List<Item> files,int depth,boolean guest) throws Exception {
        if(depth>32 || !ID.matcher(cid).matches() || !seen.add(cid)) return;
        String url=API+"/contents/"+cid+"?cache=true"+(pass.isEmpty()?"":"&password="+hash(pass));
        JSONObject data=json(url,auth,false,guest,"Folder listing");
        if(data.has("password") && !"passwordOk".equals(data.optString("passwordStatus"))) throw new ServiceError("Folder password required or incorrect.");
        JSONObject children=data.optJSONObject("children");
        if(children==null) return;
        Iterator<String> keys=children.keys();
        while(keys.hasNext()) {
            JSONObject child=children.optJSONObject(keys.next());
            if(child==null) continue;
            String name=safeName(child.optString("name"));
            if("folder".equals(child.optString("type"))) {
                collect(child.optString("id"),auth,pass,folder.isEmpty()?name:folder+"/"+name,seen,files,depth+1,guest);
            } else if("file".equals(child.optString("type"))) {
                String mime=child.optString("mimetype");
                if(IMAGE.matcher(name).matches() || mime.startsWith("image/")) {
                    if(!mime.startsWith("image/")) {
                        mime=URLConnection.guessContentTypeFromName(name);
                        if(mime==null || !mime.startsWith("image/")) mime="image/jpeg";
                    }
                    String direct=child.optString("link");
                    if(!direct.isEmpty()) files.add(new Item(name,direct,folder,mime));
                }
            }
        }
    }
    private void save(Item item,String cid,String auth) throws Exception {
        HttpURLConnection c=open(item.url,auth,false,false,true,"Image request");
        Uri uri=null;
        try {
            String type=c.getContentType();
            if(type!=null && (type.startsWith("text/") || type.contains("json"))) throw new IOException("Not an image");
            ContentValues v=new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME,item.name);
            v.put(MediaStore.Images.Media.MIME_TYPE,item.mime);
            v.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/GoFile/"+cid+(item.folder.isEmpty()?"":"/"+item.folder));
            v.put(MediaStore.Images.Media.IS_PENDING,1);
            uri=getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v);
            if(uri==null) throw new IOException("Could not create gallery entry");
            try(InputStream in=c.getInputStream(); OutputStream out=getContentResolver().openOutputStream(uri)) {
                if(out==null) throw new IOException("Could not open gallery entry");
                byte[] buf=new byte[65536]; int n; long bytes=0;
                while((n=in.read(buf))!=-1){out.write(buf,0,n);bytes+=n;}
                if(bytes==0) throw new IOException("Empty file");
            }
            v.clear(); v.put(MediaStore.Images.Media.IS_PENDING,0);
            getContentResolver().update(uri,v,null,null); uri=null;
        } finally {
            c.disconnect();
            if(uri!=null) getContentResolver().delete(uri,null,null);
        }
    }
    @Override protected void onDestroy(){super.onDestroy(); worker.shutdown();}
}
