package com.gagyebu.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 붙여 넣은 글에서 연결 키를 찾는다. (안드로이드 기능을 안 써서 PC에서 테스트할 수 있다) */
final class PairKey {
  private static final int LENGTH = 67;   // gb_ + 64자
  private static final Pattern KEY = Pattern.compile("gb_[0-9a-f]{64}(?![0-9a-f])");
  // 복사할 때 섞여 들어오는 빈칸과 안 보이는 글자
  private static final Pattern JUNK = Pattern.compile("[\\s\\u00a0\\u00ad\\u200b-\\u200f\\u2060\\ufeff]+");

  private static String tidy(String s) { return s == null ? "" : JUNK.matcher(s).replaceAll("").toLowerCase(java.util.Locale.ROOT); }

  /** 키가 없으면 null. 여러 번 붙여 넣었으면 마지막 것을 쓴다. */
  static String find(String text) {
    Matcher m = KEY.matcher(tidy(text));
    String key = null;
    while (m.find()) key = m.group();
    return key;
  }

  /** 왜 키가 아닌지. 비밀 값이 화면에 남지 않게 내용은 보여 주지 않는다. */
  static String problem(String text) {
    String t = tidy(text);
    if (t.isEmpty()) return "복사된 글자가 없어요. 가계부에서 연결 키 옆의 '복사'를 다시 눌러 주세요.";
    int at = t.indexOf("gb_");
    if (at < 0) return "복사된 글자가 연결 키가 아니에요 (" + t.length() + "자). 가계부에서 연결 키 옆의 '복사'를 다시 눌러 주세요.";
    return "연결 키가 잘렸거나 다른 글자가 섞였어요 (" + (t.length() - at) + "자, 원래 " + LENGTH + "자). 다시 복사해 주세요.";
  }

  /**
   * 가계부에서 넘어온 키를 받아도 되나: 이 앱이 방금 만든 일회용 번호와 같아야 한다.
   * (이걸 안 보면 아무 사이트나 남의 키를 넣어서 결제 알림을 빼 갈 수 있다)
   */
  static boolean accepts(String made, long madeAt, String given, long now) {
    if (made == null || made.length() != 32 || given == null || now < madeAt || now - madeAt > 30 * 60_000L) return false;
    return java.security.MessageDigest.isEqual(made.getBytes(java.nio.charset.StandardCharsets.UTF_8), given.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  private PairKey() {}
}
