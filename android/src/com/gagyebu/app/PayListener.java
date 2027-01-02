package com.gagyebu.app;

import android.app.Notification;
import android.content.ComponentName;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** 알림이 뜰 때마다 안드로이드가 불러 준다. 고른 앱의 결제 알림만 보내고 나머지는 바로 잊는다. */
public class PayListener extends NotificationListenerService {
  @Override public void onListenerConnected() { Relay.flushSoon(this); }
  @Override public void onListenerDisconnected() { requestRebind(new ComponentName(this, PayListener.class)); }

  @Override public void onNotificationPosted(StatusBarNotification sbn) {
    String pkg = sbn.getPackageName();
    if (!Filter.APPS.containsKey(pkg)) return;          // 다른 앱은 내용을 꺼내 보지도 않는다
    Notification n = sbn.getNotification();
    if ((n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_ONGOING_EVENT)) != 0) return;
    String title = str(n.extras.getCharSequence(Notification.EXTRA_TITLE));
    if (!Filter.wants(pkg, title, n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION))) return;   // 카톡 대화는 여기서 끝
    Vault v = new Vault(this);
    if (!v.appOn(pkg)) return;

    LocalDate posted = Instant.ofEpochMilli(sbn.getPostTime()).atZone(ZoneId.of("Asia/Seoul")).toLocalDate();
    String text = text(n.extras);
    String out = Filter.payload(pkg, title, text, posted);
    if (out == null || v.token() == null || v.seenBefore(pkg, text, n.when)) return;
    try { v.add(out); } catch (Exception e) { v.setStatus("저장하지 못했어요"); return; }
    Relay.flushSoon(this);
  }

  private static String str(CharSequence s) { return s == null ? "" : s.toString(); }

  /** 문자 앱은 대화 묶음의 마지막 글, 나머지는 펼친 글이 있으면 그걸 쓴다 */
  private static String text(Bundle e) {
    Parcelable[] msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
    if (msgs != null && msgs.length > 0 && msgs[msgs.length - 1] instanceof Bundle) {
      String last = str(((Bundle) msgs[msgs.length - 1]).getCharSequence("text"));
      if (!last.isBlank()) return last;
    }
    String big = str(e.getCharSequence(Notification.EXTRA_BIG_TEXT)), normal = str(e.getCharSequence(Notification.EXTRA_TEXT));
    return big.length() >= normal.length() ? big : normal;
  }
}
