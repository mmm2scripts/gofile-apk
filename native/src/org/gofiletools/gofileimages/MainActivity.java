package org.gofiletools.gofileimages;

import android.app.Activity;
import android.os.Bundle;
import android.content.ContentValues;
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

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        root.setPadding(pad,pad,pad,pad);
        TextView title = new TextView(this);
        title.setText("GoFile Images"); title.setTextSize(26);
        root.addView(title);
        TextView desc = new TextView(this);
        desc.setText("Save images from GoFile folders you are authorized to access.");
        root.addView(desc);
        link = field("GoFile link or folder ID", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        password = field("Folder password (if required)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token = field("Your GoFile account token (optional)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(link); root.addView(password); root.addView(token);
        start = new Button(this); start.setText("Download images"); root.addView(start);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); root.addView(progress);
        scroll = new ScrollView(this); log = new TextView(this); log.setTextIsSelectable(true);
        log.setText("Ready."); scroll.addView(log);
        root.addView(scroll, new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        start.setOnClickListener(v -> begin());
    }
    private EditText field(String hint, int type) {
        EditText e = new EditText(this); e.setSingleLine(true); e.setHint(hint); e.setInputType(type); return e;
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
        final String supplied = token.getText().toString().trim();
        start.setEnabled(false); log.setText("Connecting..."); progress.setProgress(0);
        worker.execute(() -> {
            try {
                String auth = supplied.isEmpty() ? guestToken() : supplied;
                List<Item> files = new ArrayList<>();
                collect(cid,auth,pass,"",new HashSet<>(),files,0);
                note("Found " + files.size() + " images.");
                int ok=0, bad=0;
                for (int i=0;i<files.size();i++) {
                    Item item=files.get(i); note("["+(i+1)+"/"+files.size()+"] "+item.name);
                    try { save(item,cid,auth); ok++; } catch(Exception e) { bad++; note("Could not save this image."); }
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
    private static HttpURLConnection open(String url, String auth, boolean post) throws Exception {
        URL current=new URL(url);
        for(int redirects=0;redirects<5;redirects++) {
            if(!trusted(current)) throw new ServiceError("Unexpected download host.");
            HttpURLConnection c=(HttpURLConnection)current.openConnection();
            c.setConnectTimeout(30000); c.setReadTimeout(60000); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent","GoFileImages/2.0");
            if(!auth.isEmpty()) c.setRequestProperty("Authorization","Bearer "+auth);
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
            if(code<200 || code>=300) { c.disconnect(); throw new ServiceError("GoFile returned HTTP "+code+". Check your access permissions."); }
            return c;
        }
        throw new ServiceError("Too many redirects.");
    }
    private static JSONObject json(String url, String auth, boolean post) throws Exception {
        HttpURLConnection c=open(url,auth,post);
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
    private static String guestToken() throws Exception { return json(API+"/accounts","",true).getString("token"); }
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
    private void collect(String cid,String auth,String pass,String folder,Set<String> seen,List<Item> files,int depth) throws Exception {
        if(depth>32 || !ID.matcher(cid).matches() || !seen.add(cid)) return;
        String url=API+"/contents/"+cid+"?cache=true"+(pass.isEmpty()?"":"&password="+hash(pass));
        JSONObject data=json(url,auth,false);
        JSONObject children=data.optJSONObject("children");
        if(children==null) return;
        Iterator<String> keys=children.keys();
        while(keys.hasNext()) {
            JSONObject child=children.optJSONObject(keys.next());
            if(child==null) continue;
            String name=safeName(child.optString("name"));
            if("folder".equals(child.optString("type"))) {
                collect(child.optString("id"),auth,pass,folder.isEmpty()?name:folder+"/"+name,seen,files,depth+1);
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
        HttpURLConnection c=open(item.url,auth,false);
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
