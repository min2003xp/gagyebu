package com.gagyebu.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONException;

/** 연결 키와 아직 못 보낸 알림을 암호화해서 보관한다. 암호 열쇠는 폰의 보안 칩(Keystore)에 있어 꺼낼 수 없다. */
final class Vault {
  private static final String ALIAS = "gagyebu-vault";
  private static final int MAX_QUEUE = 50, MAX_SEEN = 200;
  private final SharedPreferences p;

  Vault(Context c) { p = c.getApplicationContext().getSharedPreferences("vault", Context.MODE_PRIVATE); }

  private static SecretKey key() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
    if (k != null) return k;
    KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
    return g.generateKey();
  }

  private void put(String name, String value) throws Exception {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, key());
    byte[] iv = c.getIV(), ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
    byte[] all = Arrays.copyOf(iv, iv.length + ct.length);
    System.arraycopy(ct, 0, all, iv.length, ct.length);
    p.edit().putString(name, Base64.encodeToString(all, Base64.NO_WRAP)).commit();
  }

  private String get(String name) {
    String s = p.getString(name, null);
    if (s == null) return null;
    try {
      byte[] all = Base64.decode(s, Base64.NO_WRAP);
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
      return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    } catch (Exception e) { return null; }
  }

  String token() { return get("token"); }
  void setToken(String t) throws Exception { put("token", t); setRevoked(false); }
  /** 가계부에서 이 폰의 연결을 지웠나. 못 보낸 결제는 남겨 뒀다가 다시 연결하면 보낸다 */
  void setRevoked(boolean on) { p.edit().putBoolean("revoked", on).commit(); }
  boolean revoked() { return p.getBoolean("revoked", false); }
  boolean connected() { return token() != null && !revoked(); }
  void clearToken() { synchronized (Vault.class) { p.edit().remove("token").remove("queue").remove("revoked").commit(); } }

  /** 가계부에서 키를 넘겨받을 때 쓸 일회용 번호를 새로 만든다 */
  String newPair() {
    byte[] b = new byte[16];
    new java.security.SecureRandom().nextBytes(b);
    StringBuilder s = new StringBuilder();
    for (byte x : b) s.append(String.format("%02x", x));
    p.edit().putString("pair", s.toString()).putLong("pairAt", System.currentTimeMillis()).commit();
    return s.toString();
  }
  /** 번호가 맞으면 true. 한 번 쓰면 버린다 */
  boolean usePair(String given) {
    synchronized (Vault.class) {
      if (!PairKey.accepts(p.getString("pair", null), p.getLong("pairAt", 0), given, System.currentTimeMillis())) return false;
      p.edit().remove("pair").remove("pairAt").commit();
      return true;
    }
  }

  /** 받을 앱. 직접 바꾸기 전에는 기본값을 따른다 */
  boolean appOn(String pkg) { return p.getBoolean("on:" + pkg, Filter.DEFAULT_ON.contains(pkg)); }
  void setApp(String pkg, boolean on) { p.edit().putBoolean("on:" + pkg, on).apply(); }

  String status() { return p.getString("status", ""); }
  void setStatus(String s) { p.edit().putString("status", s).apply(); }

  // 못 보낸 알림 줄 세우기 ------------------------------------------------
  private JSONArray queue() {
    String s = get("queue");
    try { return s == null ? new JSONArray() : new JSONArray(s); } catch (JSONException e) { return new JSONArray(); }
  }
  int waiting() { synchronized (Vault.class) { return queue().length(); } }
  void add(String text) throws Exception {
    synchronized (Vault.class) {
      JSONArray q = queue();
      while (q.length() >= MAX_QUEUE) q.remove(0);
      put("queue", q.put(text).toString());
    }
  }
  String peek() { synchronized (Vault.class) { return queue().optString(0, null); } }
  void drop(String text) throws Exception {
    synchronized (Vault.class) {
      JSONArray q = queue();
      if (q.length() > 0 && text.equals(q.optString(0))) { q.remove(0); put("queue", q.toString()); }
    }
  }

  /** 같은 알림이 다시 올라온 건지 본다. 내용 대신 지문만 기억한다. */
  boolean seenBefore(String pkg, String text, long when) {
    // 글에 시각이 있으면 글이 같을 때 같은 결제, 없으면 알림 시각까지 같아야 같은 결제
    String id = pkg + "|" + (Filter.TIME.matcher(text).find() ? "" : when) + "|" + text;
    String h;
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
      h = Base64.encodeToString(Arrays.copyOf(d, 12), Base64.NO_WRAP);
    } catch (Exception e) { return false; }
    synchronized (Vault.class) {
      List<String> seen = new ArrayList<>(Arrays.asList(p.getString("seen", "").split(" ")));
      if (seen.contains(h)) return true;
      seen.add(h);
      while (seen.size() > MAX_SEEN) seen.remove(0);
      p.edit().putString("seen", String.join(" ", seen).trim()).commit();
      return false;
    }
  }
}
