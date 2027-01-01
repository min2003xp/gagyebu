package com.gagyebu.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * 가계부 화면을 크롬 엔진으로 전체 화면에 띄운다 (Trusted Web Activity).
 * 크롬의 로그인·변경 알림을 그대로 쓰고, 가계부를 고치면 앱을 다시 깔지 않아도 반영된다.
 */
public class MainActivity extends Activity {
  static final String CHROME = "com.android.chrome";
  private static final Uri HOME = Uri.parse("https://min2003xp.github.io/gagyebu/?app=android");
  private static final String SERVICE = "android.support.customtabs.ICustomTabsService";
  private static final String CALLBACK = "android.support.customtabs.ICustomTabsCallback";
  private static final int NEW_SESSION = IBinder.FIRST_CALL_TRANSACTION + 2;

  // 크롬이 "이 화면을 띄운 앱이 누구인지" 확인할 때 쓰는 연결표
  private final Binder session = new Binder() {
    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags);
      if (reply != null) { reply.writeNoException(); reply.writeInt(0); }
      return true;
    }
  };
  private final Handler main = new Handler(Looper.getMainLooper());
  private boolean bound, opened, left;

  private final ServiceConnection conn = new ServiceConnection() {
    @Override public void onServiceConnected(ComponentName name, IBinder chrome) {
      Parcel d = Parcel.obtain(), r = Parcel.obtain();
      boolean ok = false;
      try {
        d.writeInterfaceToken(SERVICE);
        d.writeStrongBinder(session);
        chrome.transact(NEW_SESSION, d, r, 0);
        r.readException();
        ok = r.readInt() != 0;
      } catch (Exception e) { /* 아래에서 일반 창으로 연다 */
      } finally { d.recycle(); r.recycle(); }
      open(ok);
    }
    @Override public void onServiceDisconnected(ComponentName name) {}
  };

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    session.attachInterface(null, CALLBACK);
    Vault v = new Vault(this);
    // 설정이 끝나기 전에는 설정 화면부터. 설정 화면의 '가계부 열기'로 왔으면 바로 연다
    if (!getIntent().getBooleanExtra("open", false) && (!v.connected() || !SetupActivity.allowed(this))) {
      startActivity(new Intent(this, SetupActivity.class));
      finish();
      return;
    }
    if (saved != null) { opened = true; return; }
    Intent i = new Intent("android.support.customtabs.action.CustomTabsService").setPackage(CHROME);
    bound = bindService(i, conn, Context.BIND_AUTO_CREATE | Context.BIND_WAIVE_PRIORITY);
    if (!bound) open(false);
    else main.postDelayed(() -> open(false), 3000);   // 크롬이 대답이 없으면 그냥 연다
  }

  private void open(boolean trusted) {
    if (opened || isFinishing()) return;
    opened = true;
    // 가계부에서 언제든 버튼 하나로 연결할 수 있게 일회용 번호를 같이 넘긴다. '#' 뒤는 인터넷으로 전송되지 않는다
    boolean connect = getIntent().getBooleanExtra("connect", false);
    // fragment() 는 '=' 를 %3D 로 바꿔서 가계부가 번호를 못 알아본다
    Uri home = HOME.buildUpon().encodedFragment((connect ? "connect=" : "pair=") + new Vault(this).newPair()).build();
    Intent i = new Intent(Intent.ACTION_VIEW, home).setPackage(CHROME);
    Bundle b = new Bundle();
    b.putBinder("android.support.customtabs.extra.SESSION", trusted ? session : null);
    i.putExtras(b);
    i.putExtra("android.support.customtabs.extra.LAUNCH_AS_TRUSTED_WEB_ACTIVITY", trusted);
    i.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", 0xFF2F7D6D);
    try { startActivity(i); }
    catch (ActivityNotFoundException e) { startActivity(new Intent(Intent.ACTION_VIEW, home)); }
  }

  @Override protected void onStop() { super.onStop(); left = true; }
  @Override protected void onRestart() { super.onRestart(); if (opened && left) finish(); }   // 가계부에서 뒤로 가면 앱도 닫는다
  @Override protected void onDestroy() {
    main.removeCallbacksAndMessages(null);
    if (bound) unbindService(conn);
    super.onDestroy();
  }
}
