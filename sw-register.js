// 서비스 워커 등록 (보안 설정 CSP 가 HTML 안의 코드를 막으므로 파일로 따로 둔다)
if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => navigator.serviceWorker.register('sw.js').catch(console.error));
}
