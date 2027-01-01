package com.gagyebu.app;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Map;

/** 결제 알림 설정: 알림 접근 허용, 연결 키, 받을 앱 */
public class SetupActivity extends Activity {
  private Vault vault;
  private LinearLayout box;
  private TextView access, keyState, keyError, status;
  private EditText key;
  private Button forget;

  static boolean allowed(Context c) {
    return c.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(new ComponentName(c, PayListener.class));
  }

  private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
  private TextView text(String s, int sp, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(sp);
    if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
    t.setPadding(0, dp(bold ? 22 : 4), 0, dp(4));
    box.addView(t);
    return t;
  }
  private Button button(String s, View.OnClickListener l) {
    Button b = new Button(this);
    b.setText(s);
    b.setAllCaps(false);
    b.setOnClickListener(l);
    box.addView(b);
    return b;
  }
  private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (getActionBar() != null) getActionBar().hide();
    vault = new Vault(this);
    box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(box);
    setContentView(scroll);
    scroll.setOnApplyWindowInsetsListener((v, in) -> {
      Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
      v.setPadding(i.left, i.top, i.right, i.bottom);
      return WindowInsets.CONSUMED;
    });
    box.setPadding(dp(22), dp(10), dp(22), dp(30));

    text("결제 알림 설정", 24, true);
    text("아래에서 고른 앱의 결제 알림만 보내고, 그중 가계부에 등록한 카드·상품권만 들어가요. 인증번호와 일반 대화는 보내지 않아요.", 14, false);

    text("1. 알림 접근 허용", 17, true);
    access = text("", 14, false);
    button("알림 접근 설정 열기", v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(this, PayListener.class).flattenToString())));

    text("2. 연결 키", 17, true);
    keyState = text("", 14, false);
    button("가계부 열어서 키 만들기", v -> startActivity(new Intent(this, MainActivity.class).putExtra("open", true)));
    button("복사한 키로 연결하기", v -> saveKey(copied()));
    keyError = text("", 14, false);
    keyError.setTextColor(0xFFE5735F);
    keyError.setVisibility(View.GONE);
    text("버튼이 안 되면 아래 칸에 직접 붙여 넣어 주세요.", 13, false);
    key = new EditText(this);
    key.setHint("gb_ 로 시작하는 연결 키");
    key.setSingleLine(true);
    key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    key.setSaveEnabled(false);
    box.addView(key);
    button("직접 넣은 키로 연결하기", v -> saveKey(key.getText().toString()));
    forget = button("이 폰에서 연결 키 지우기", v -> { vault.clearToken(); vault.setStatus(""); refresh(); toast("지웠어요"); });

    text("3. 결제 알림을 받을 앱", 17, true);
    for (Map.Entry<String, String> a : Filter.APPS.entrySet()) {
      String name;
      try {
        PackageManager pm = getPackageManager();
        name = pm.getApplicationLabel(pm.getApplicationInfo(a.getKey(), 0)).toString();
      } catch (PackageManager.NameNotFoundException e) { continue; }
      CheckBox c = new CheckBox(this);
      c.setText(a.getValue().isEmpty() ? name + " (카드 문자)" : name.equals(a.getValue()) ? name : name + " · " + a.getValue());
      c.setChecked(vault.appOn(a.getKey()));
      c.setOnCheckedChangeListener((v, on) -> vault.setApp(a.getKey(), on));
      box.addView(c);
    }

    text("상태", 17, true);
    status = text("", 14, false);
    button("가계부 열기", v -> startActivity(new Intent(this, MainActivity.class).putExtra("open", true)));
  }

  @Override protected void onResume() { super.onResume(); refresh(); Relay.flushSoon(this); }

  private void refresh() {
    boolean has = vault.token() != null;
    access.setText(allowed(this) ? "✅ 허용돼 있어요" : "⬜ 아직이에요. 아래 버튼을 눌러 '우리집 가계부'를 켜 주세요.");
    keyState.setText(has ? "✅ 연결돼 있어요 (키는 다시 보여주지 않아요)" : "⬜ 아직이에요. 가계부 → 설정 → 결제 자동 입력 → '이 폰 연결하기'에서 복사해 붙여 넣어 주세요.");
    forget.setVisibility(has ? View.VISIBLE : View.GONE);
    int w = vault.waiting();
    String s = vault.status();
    status.setText((s.isEmpty() ? "아직 보낸 결제 알림이 없어요" : s) + (w > 0 ? "\n보내기 대기 " + w + "건" : ""));
  }

  /** 버튼을 눌렀을 때만 복사해 둔 글자를 읽는다 */
  private String copied() {
    ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
    CharSequence s = c == null || c.getItemCount() == 0 ? null : c.getItemAt(0).coerceToText(this);
    return s == null ? "" : s.toString();
  }

  private void fail(String why) { keyError.setText(why); keyError.setVisibility(View.VISIBLE); }

  private void saveKey(String input) {
    String t = PairKey.find(input);
    if (t == null) { fail(PairKey.problem(input)); return; }
    keyError.setVisibility(View.GONE);
    toast("확인하는 중…");
    Relay.IO.execute(() -> {
      int code = Relay.post(t, "연결 확인").code;    // 결제 글이 아니라서 서버는 키만 확인하고 아무것도 저장하지 않는다
      runOnUiThread(() -> {
        if (code != 200) { fail(code == 401 ? "서버가 모르는 키예요. 이미 끊은 키일 수 있으니 새로 만들어 주세요." : code == 0 ? "서버에 연결하지 못했어요. 인터넷을 확인해 주세요." : "서버 오류 (" + code + ")"); return; }
        try { vault.setToken(t); } catch (Exception e) { fail("키는 맞는데 폰에 저장하지 못했어요."); return; }
        key.setText("");
        getSystemService(ClipboardManager.class).clearPrimaryClip();   // 복사해 둔 키를 남기지 않는다
        vault.setStatus("");
        refresh();
        toast("연결됐어요!");
      });
    });
  }
}
