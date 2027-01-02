package com.gagyebu.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;

import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Map;

/** 결제 알림 설정: 할 일 두 가지만 크게 보여 주고, 나머지는 '자세한 설정'에 접어 둔다 */
public class SetupActivity extends Activity {
  private Vault vault;
  private LinearLayout page, more;
  private TextView title, lead, error, status;
  private Step allow, connect;
  private Button open, toggle, paste, forget;
  private int cText, cMuted, cCard, cLine, cAccent, cOnAccent, cWarn;

  static boolean allowed(Context c) {
    return c.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(new ComponentName(c, PayListener.class));
  }

  // 화면 조각 ------------------------------------------------------------
  private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

  private GradientDrawable shape(int fill, int line) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(dp(16));
    if (line != 0) d.setStroke(dp(1), line);
    return d;
  }

  private <T extends View> T add(LinearLayout to, T v, int top) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    p.topMargin = dp(top);
    to.addView(v, p);
    return v;
  }

  private TextView text(LinearLayout to, String s, int sp, int color, boolean bold, int top) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(sp);
    t.setTextColor(color);
    t.setLineSpacing(0, 1.15f);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return add(to, t, top);
  }

  private Button button(LinearLayout to, String s, boolean main, int top, Runnable r) {
    Button b = new Button(this);
    b.setText(s);
    b.setAllCaps(false);
    b.setTextSize(16);
    b.setStateListAnimator(null);
    b.setMinHeight(dp(50));
    paint(b, main);
    b.setOnClickListener(v -> r.run());
    return add(to, b, top);
  }
  private void paint(Button b, boolean main) {
    b.setBackground(shape(main ? cAccent : cCard, main ? 0 : cLine));
    b.setTextColor(main ? cOnAccent : cText);
  }

  /** 할 일 한 칸. 끝나면 버튼이 사라지고 체크만 남는다 */
  private final class Step {
    final LinearLayout card = new LinearLayout(SetupActivity.this);
    final TextView name, desc;
    final Button go;
    final String label;
    Step(String number, String label, String why, String action, Runnable r) {
      this.label = number + " " + label;
      card.setOrientation(LinearLayout.VERTICAL);
      card.setBackground(shape(cCard, 0));
      card.setPadding(dp(18), dp(16), dp(18), dp(16));
      add(page, card, 12);
      name = text(card, this.label, 17, cText, true, 0);
      desc = text(card, why, 14, cMuted, false, 4);
      go = button(card, action, true, 12, r);
    }
    void show(boolean done, boolean next) {
      name.setText(done ? "✅ " + label.substring(2) : label);
      desc.setVisibility(done ? View.GONE : View.VISIBLE);
      go.setVisibility(done ? View.GONE : View.VISIBLE);
      paint(go, next);
    }
  }

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (getActionBar() != null) getActionBar().hide();
    vault = new Vault(this);
    // 가계부 화면과 같은 색
    boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    cText = dark ? 0xFFECEEED : 0xFF1D1F1E; cMuted = dark ? 0xFF9AA19E : 0xFF6B706D; cCard = dark ? 0xFF1C1F1E : 0xFFFFFFFF;
    cLine = dark ? 0xFF2D312F : 0xFFE4E2DC; cAccent = dark ? 0xFF5BBFA8 : 0xFF2F7D6D; cOnAccent = dark ? 0xFF0D1A17 : 0xFFFFFFFF;
    cWarn = dark ? 0xFFF0806A : 0xFFC9503A;

    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    page.setPadding(dp(20), dp(24), dp(20), dp(32));
    ScrollView scroll = new ScrollView(this);
    scroll.setBackgroundColor(dark ? 0xFF121413 : 0xFFF5F4F0);
    scroll.addView(page);
    setContentView(scroll);
    scroll.setOnApplyWindowInsetsListener((v, in) -> {
      Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
      v.setPadding(i.left, i.top, i.right, i.bottom);
      return WindowInsets.CONSUMED;
    });

    title = text(page, "", 24, cText, true, 0);
    lead = text(page, "", 15, cMuted, false, 6);
    allow = new Step("1.", "알림 읽기 허용", "목록에서 '우리집 가계부'를 켜 주세요. 결제 알림만 쓰고, 인증번호나 대화는 보내지 않아요.", "허용하러 가기", this::openAccess);
    connect = new Step("2.", "가계부와 연결", "누르면 가계부가 잠깐 열렸다가 바로 연결돼요.", "연결하기",
        () -> openLedger(true));
    error = text(page, "", 14, cWarn, false, 12);
    error.setVisibility(View.GONE);
    status = text(page, "", 14, cMuted, false, 14);
    open = button(page, "가계부 열기", true, 18, () -> openLedger(false));

    toggle = button(page, "", false, 10, () -> showMore(more.getVisibility() != View.VISIBLE));
    more = new LinearLayout(this);
    more.setOrientation(LinearLayout.VERTICAL);
    add(page, more, 0);
    text(more, "결제 알림을 받을 앱", 15, cText, true, 18);
    text(more, "폰 설정에서 그 앱의 알림이 꺼져 있으면 들어오지 않아요.", 14, cMuted, false, 4);
    for (Map.Entry<String, String> a : Filter.APPS.entrySet()) {
      String name;
      try {
        PackageManager pm = getPackageManager();
        name = pm.getApplicationLabel(pm.getApplicationInfo(a.getKey(), 0)).toString();
      } catch (PackageManager.NameNotFoundException e) { continue; }
      CheckBox c = new CheckBox(this);
      c.setText(name + Filter.note(a.getKey()));
      c.setTextColor(cText);
      c.setChecked(vault.appOn(a.getKey()));
      c.setOnCheckedChangeListener((v, on) -> vault.setApp(a.getKey(), on));
      add(more, c, 0);
    }
    paste = button(more, "복사해 둔 키로 연결하기", false, 14, () -> saveKey(copied(), true));
    button(more, "알림 읽기 허용 바꾸기", false, 8, this::openAccess);
    forget = button(more, "이 폰 연결 끊기", false, 8, () -> new AlertDialog.Builder(this)
        .setMessage("연결을 끊으면 이 폰의 결제가 더 이상 가계부로 가지 않아요.")
        .setNegativeButton("취소", null)
        .setPositiveButton("끊기", (d, w) -> { vault.clearToken(); vault.setStatus(""); refresh(); }).show());
    forget.setTextColor(cWarn);
    showMore(false);

    if (saved == null) receiveKey(getIntent());
  }

  private void showMore(boolean on) {
    more.setVisibility(on ? View.VISIBLE : View.GONE);
    toggle.setText(on ? "자세한 설정 접기" : "자세한 설정");
  }
  private void openAccess() {
    startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(this, PayListener.class).flattenToString()));
  }
  private void openLedger(boolean toConnect) {
    error.setVisibility(View.GONE);
    startActivity(new Intent(this, MainActivity.class).putExtra("open", true).putExtra("connect", toConnect));
  }

  @Override protected void onResume() { super.onResume(); refresh(); Relay.flushSoon(this); verify(); }

  /** 가계부에서 연결을 지웠을 수 있으니 열 때마다 서버에 물어본다 */
  private void verify() {
    String t = vault.token();
    if (t == null) return;
    Relay.IO.execute(() -> {
      int code = Relay.post(t, "연결 확인").code;
      if (code != 200 && code != 401) return;      // 인터넷이 안 되는 것과 끊긴 것은 다르다
      runOnUiThread(() -> {
        if (!t.equals(vault.token())) return;      // 그 사이 새로 연결했다
        vault.setRevoked(code == 401);
        refresh();
      });
    });
  }

  private void refresh() {
    boolean a = allowed(this), c = vault.connected(), cut = vault.revoked(), done = a && c;
    title.setText(done ? "✅ 준비 끝" : cut ? "연결이 끊겼어요" : "결제 자동 입력");
    lead.setText(done ? "카드나 상품권으로 결제하면 가계부에 '확인할 결제'가 떠요. 눌러서 확인만 하면 돼요." : cut ? "가계부에서 이 폰의 연결이 지워졌어요. 다시 연결하면 돼요." : "두 가지만 하면 결제가 가계부로 들어와요.");
    allow.show(a, true);
    connect.show(c, a);              // 1번을 먼저 하도록, 끝나기 전에는 2번을 흐리게
    allow.card.setVisibility(done ? View.GONE : View.VISIBLE);
    connect.card.setVisibility(done ? View.GONE : View.VISIBLE);
    paint(open, done);
    paste.setVisibility(c ? View.GONE : View.VISIBLE);
    forget.setVisibility(c ? View.VISIBLE : View.GONE);
    int w = vault.waiting();
    String s = vault.status();
    status.setVisibility(c || w > 0 ? View.VISIBLE : View.GONE);
    status.setText(!c ? "못 보낸 결제 " + w + "건은 다시 연결하면 들어가요." : (s.isEmpty() ? "아직 들어온 결제가 없어요." : "최근: " + s) + (w > 0 ? "\n보내기 대기 " + w + "건" : ""));
  }

  // 연결 키 --------------------------------------------------------------
  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); receiveKey(i); }

  /** 가계부가 넘겨준 키를 받는다 */
  private void receiveKey(Intent i) {
    String k = i.getStringExtra("key"), pair = i.getStringExtra("pair");
    i.replaceExtras((Bundle) null);   // 키를 화면 정보에 남기지 않는다
    setIntent(new Intent());
    if (k == null) return;
    if (!vault.usePair(pair)) { fail("시간이 지났거나 이 앱에서 시작한 연결이 아니에요. '연결하기'를 다시 눌러 주세요."); return; }
    saveKey(k, false);
  }

  /** 버튼을 눌렀을 때만 복사해 둔 글자를 읽는다 */
  private String copied() {
    ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
    CharSequence s = c == null || c.getItemCount() == 0 ? null : c.getItemAt(0).coerceToText(this);
    return s == null ? "" : s.toString();
  }

  private void fail(String why) { error.setText(why); error.setVisibility(View.VISIBLE); }

  private void saveKey(String input, boolean fromClipboard) {
    String t = PairKey.find(input);
    if (t == null) { fail(PairKey.problem(input)); return; }
    error.setVisibility(View.GONE);
    Toast.makeText(this, "확인하는 중…", Toast.LENGTH_SHORT).show();
    Relay.IO.execute(() -> {
      int code = Relay.post(t, "연결 확인").code;    // 결제 글이 아니라서 서버는 키만 확인하고 아무것도 저장하지 않는다
      runOnUiThread(() -> {
        if (code != 200) { fail(code == 401 ? "서버가 모르는 키예요. '연결하기'를 다시 눌러 주세요." : code == 0 ? "인터넷에 연결되지 않았어요. 잠시 뒤 다시 해 주세요." : "서버 오류예요 (" + code + "). 잠시 뒤 다시 해 주세요."); return; }
        try { vault.setToken(t); } catch (Exception e) { fail("폰에 저장하지 못했어요. 다시 해 주세요."); return; }
        if (fromClipboard) getSystemService(ClipboardManager.class).clearPrimaryClip();   // 복사해 둔 키를 남기지 않는다
        vault.setStatus("");
        refresh();
        Toast.makeText(this, "연결됐어요!", Toast.LENGTH_LONG).show();
      });
    });
  }
}
