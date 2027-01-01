package com.gagyebu.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** 우리 서버 한 곳으로만 보낸다. 주소는 코드에 박혀 있어 밖에서 바꿀 수 없다. */
final class Relay {
  private static final String URL_INGEST = "https://vhxbwcuyjbyzaxsmdbct.supabase.co/functions/v1/ingest";
  static final ExecutorService IO = Executors.newSingleThreadExecutor();

  /** code: HTTP 상태 번호, 인터넷이 안 되면 0. unregistered: 가계부에 등록 안 된 결제수단이라 서버가 버렸다 */
  static final class Reply {
    final int code; final boolean unregistered;
    Reply(int code, boolean unregistered) { this.code = code; this.unregistered = unregistered; }
  }

  static Reply post(String token, String text) {
    HttpsURLConnection c = null;
    try {
      c = (HttpsURLConnection) new URL(URL_INGEST).openConnection();
      c.setInstanceFollowRedirects(false);
      c.setConnectTimeout(15000);
      c.setReadTimeout(20000);
      c.setRequestMethod("POST");
      c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
      c.setRequestProperty("x-ingest-token", token);
      try (OutputStream o = c.getOutputStream()) { o.write(text.getBytes(StandardCharsets.UTF_8)); }
      int code = c.getResponseCode();
      try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) { 
        String body = in == null ? "" : new String(in.readNBytes(4096), StandardCharsets.UTF_8);
        return new Reply(code, body.contains("\"unregistered\""));
      }
    } catch (Exception e) {
      return new Reply(0, false);
    } finally {
      if (c != null) c.disconnect();
    }
  }

  /** 줄 선 알림을 차례로 보낸다. 다 보냈으면 true, 나중에 다시 해야 하면 false */
  static synchronized boolean flush(Context ctx) {
    Vault v = new Vault(ctx);
    try {
      for (String t; (t = v.peek()) != null; ) {
        String token = v.token();
        if (token == null) return true;
        Reply r = post(token, t);
        int code = r.code;
        String now = new SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(new Date());
        if (code == 401) { v.setStatus(now + " 연결 키가 안 맞아요. 새 키를 넣어 주세요"); return true; }
        if (code == 0 || code == 429 || code >= 500) { v.setStatus(now + " 못 보냄. 자동으로 다시 시도해요"); return false; }
        v.drop(t);
        v.setStatus(now + (r.unregistered ? " 가계부에 등록 안 된 결제라 넣지 않았어요" : code == 200 ? " 결제 알림을 보냈어요" : " 서버가 받지 않았어요 (" + code + ")"));
      }
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  static void flushSoon(Context ctx) {
    Context app = ctx.getApplicationContext();
    IO.execute(() -> { if (!flush(app)) retryLater(app); });
  }

  static void retryLater(Context ctx) {
    JobScheduler js = ctx.getSystemService(JobScheduler.class);
    if (js.getPendingJob(1) != null) return;
    js.schedule(new JobInfo.Builder(1, new ComponentName(ctx, RetryJob.class))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(30_000).build());
  }

  private Relay() {}
}
