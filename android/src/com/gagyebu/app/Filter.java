package com.gagyebu.app;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 어떤 알림을 서버로 보낼지 폰 안에서 먼저 거른다. (안드로이드 기능을 안 써서 PC에서 테스트할 수 있다) */
final class Filter {
  static final String SMS = "com.samsung.android.messaging";
  private static final String TOSS = "viva.republica.toss", CHAK = "com.komscochak.m2.client", ONNURI = "com.komsco.kpay";
  private static final String KAKAO = "com.kakao.talk";
  /** 카톡은 대화가 대부분이라, 보낸 곳 이름이 이것과 똑같은 알림톡만 본다 */
  private static final Set<String> KAKAO_FROM = Set.of("토스뱅크", "토스");

  /** 처음부터 켜 두는 앱. 나머지는 설정 화면에서 직접 켠다 */
  static final Set<String> DEFAULT_ON = Set.of(TOSS, CHAK, ONNURI, KAKAO);

  /** 앱 -> 서버가 알아보는 카드·상품권 이름. 여기 없는 앱의 알림은 절대 보내지 않는다. */
  static final Map<String, String> APPS = new LinkedHashMap<>();
  static {
    APPS.put(TOSS, "토스");                                   // 토스뱅크 카드
    APPS.put(CHAK, "지역상품권 chak");                        // 성남사랑상품권
    APPS.put(ONNURI, "온누리상품권");                         // 디지털온누리
    APPS.put(KAKAO, "토스뱅크");                              // 토스뱅크 카드 알림이 카톡 알림톡으로 오는 폰도 있다
    APPS.put(SMS, "");                                        // 문자: 내용에 카드 이름이 들어 있다
    APPS.put("com.hyundaicard.appcard", "현대카드");
    APPS.put("com.shcard.smartpay", "신한카드");
    APPS.put("com.wooricard.smartapp", "우리카드");
    APPS.put("net.ib.android.smcard", "삼성카드");             // 모니모
    APPS.put("com.bccard.bcsmartapp", "BC카드");
  }

  private static final Pattern SECRET = Pattern.compile("인증\\s*번호|인증\\s*코드|비밀번호|보안\\s*코드|OTP|본인\\s*확인", Pattern.CASE_INSENSITIVE);
  private static final Pattern NOT_PAYMENT = Pattern.compile("\\(광고\\)|\\[광고\\]|결제\\s*예정|출금\\s*예정|결제일(?!시)|명세서|청구\\s*금액|결제\\s*대금|승인\\s*거절|결제\\s*실패|한도\\s*초과");
  private static final Pattern PAYMENT = Pattern.compile("승인|결제|취소|환불|충전|사용|일시불|할부");
  private static final Pattern AMOUNT = Pattern.compile("\\d\\s*원|(USD|JPY|EUR|CNY|US\\$)\\s*[\\d,.]+");
  // 문자는 친구 대화가 섞이므로 더 까다롭게: 카드사 이름 + 승인·취소 + 시각이 있거나, 기업 발신 표시가 있어야 한다
  private static final Pattern WEB_SENT = Pattern.compile("\\[?(Web|국제)\\s*발신\\]?", Pattern.CASE_INSENSITIVE);
  private static final Pattern ISSUER = Pattern.compile("카드|삼성\\s*[\\d*]{4}|KB|NH|농협|IBK|상품권|chak|페이", Pattern.CASE_INSENSITIVE);
  private static final Pattern APPROVED = Pattern.compile("승인|취소|결제|사용");
  // 토스는 송금·이자 알림과 다른 회사 카드 알림도 띄운다: 토스뱅크 카드 결제만 남긴다
  private static final Pattern TOSS_PAY = Pattern.compile("결제|승인|취소|환불");
  private static final Pattern TRANSFER = Pattern.compile("송금|입금|출금|이체|이자(?!카야)|적금|예금|대출|환전");
  private static final Pattern OTHER_CARD = Pattern.compile("(현대|신한|삼성|국민|KB|롯데|하나|우리|농협|NH|비씨|BC|기업|IBK|카카오뱅크)\\s*(체크|신용)?\\s*카드");
  static final Pattern TIME = Pattern.compile("\\d{1,2}:\\d\\d");
  private static final Pattern DATE = Pattern.compile("(?<!\\d)\\d{1,2}\\s*[/월]\\s*\\d{1,2}(?!\\d)|20\\d\\d\\s*[-./년]|(?<![\\d.])\\d{1,2}[.-]\\d{1,2}\\s+\\d{1,2}:\\d\\d");

  /** 설정 화면에서 앱 이름 옆에 붙이는 설명 */
  static String note(String pkg) { return SMS.equals(pkg) ? " (카드 문자)" : KAKAO.equals(pkg) ? " (토스뱅크 알림톡만)" : ""; }

  /** 글을 꺼내 볼 알림인가. 카톡 대화는 여기서 걸러져서 내용을 읽지도 않는다 */
  static boolean wants(String pkg, String title, boolean group) {
    if (!APPS.containsKey(pkg)) return false;
    return !KAKAO.equals(pkg) || (!group && title != null && KAKAO_FROM.contains(title.trim()));
  }

  /** 보낼 글자를 만든다. 결제 알림이 아니면 null. */
  static String payload(String pkg, String title, String text, LocalDate posted) {
    String issuer = APPS.get(pkg);
    if (issuer == null || text == null || !wants(pkg, title, false)) return null;
    boolean sms = SMS.equals(pkg), kakao = KAKAO.equals(pkg);
    if (kakao) { issuer = title.trim(); title = ""; }     // 보낸 곳 이름이 곧 카드 이름이다
    // 문자의 제목은 보낸 사람(연락처 이름일 수 있음)이라 보내지도, 검사하지도 않는다
    String body = (sms || title == null || title.isBlank() || text.contains(title) ? "" : title.trim() + "\n") + text.trim();
    if (SECRET.matcher(body).find() || NOT_PAYMENT.matcher(body).find()) return null;
    if (!PAYMENT.matcher(body).find() || !AMOUNT.matcher(body).find()) return null;
    if (sms) {
      if (!ISSUER.matcher(body).find()) return null;
      boolean card = APPROVED.matcher(body).find() && TIME.matcher(body).find();
      if (!WEB_SENT.matcher(body).find() && !card) return null;
    }
    if (TOSS.equals(pkg) || kakao) {
      if (!TOSS_PAY.matcher(body).find()) return null;
      if (TRANSFER.matcher(body).find() && !body.contains("카드")) return null;
      if (OTHER_CARD.matcher(body).find() && !body.contains("토스뱅크")) return null;
    }
    // 글에 날짜가 없으면 받은 날짜를 붙인다 (인터넷이 끊겨 다음 날 보내도 날짜가 맞게)
    String date = DATE.matcher(body).find() ? "" : String.format("%04d/%02d/%02d 수신\n", posted.getYear(), posted.getMonthValue(), posted.getDayOfMonth());
    // 카드사 이름을 맨 앞에 둔다: 가게 이름에 다른 카드사 이름이 들어 있어도 헷갈리지 않게
    String out = date + (issuer.isEmpty() || body.startsWith(issuer) ? "" : issuer + "\n") + body;
    return out.length() > 1500 ? out.substring(0, 1500) : out;
  }

  private Filter() {}
}
