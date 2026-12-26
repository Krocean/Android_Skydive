# 비슷한 저장소 조사 (2026-12-26)

GitHub 검색 약 50회와 joyride 포크 226개를 견주어 32개 저장소의 코드를 받아 읽었습니다. 실행하거나 접속해 보지는 않았습니다. 여기 적은 서버 동작은 그 저장소들의 기록이며, 이 저장소에서 실제 서버로 확인한 것이 아닙니다.

## 원본이 컴퓨터판보다 둔해 보이는 까닭

원본 Joyride는 다음 다섯 가지 때문에 같은 모델을 쓰고도 불리했습니다.

1. 휴대폰이라는 사실과 쓸 수 있는 동작을 모델에게 알리지 않습니다.
2. 추론 강도를 `low`로 고정합니다. 컴퓨터판 기록 하나는 `xhigh`였습니다.
3. 화면을 540×1170으로 줄여 보내 작은 글자가 뭉개집니다. 컴퓨터판은 1920×1080을 보냅니다.
4. 컴퓨터에서 쓰던 단축키(`cmd+space`, `cmd+l`, `cmd+tab`, 화면 이동 키 등)를 대부분 거절합니다.
5. 묶음이 겹쳐 오면 앞 묶음을 취소하고, 입력 하나가 끝날 때마다 그때까지의 화면을 모두 버립니다.

## 가져온 것

| 가져온 것 | 참고한 저장소(모두 MIT) | 이 저장소에서 |
| --- | --- | --- |
| 휴대폰 안내문(`session.context`) | [freefall](https://github.com/colonelpanic8/freefall), [JoyridePlus](https://github.com/kirankunigiri/JoyridePlus), [skyphone](https://github.com/qybaihe/skyphone) | 실제로 되는 동작만 적어 새로 씀. 서버가 거절하면 안내문 없이 다시 연결 |
| 추론 강도 고르기 | JoyridePlus | 빠르게·보통·깊게 가운데 고름 |
| 더 선명한 화면 | [jarvis-arc](https://github.com/TKasperczyk/jarvis-arc), [OpenPhoneUse](https://github.com/joungminsung/OpenPhoneUse) | 960×2080. 상대가 따라오지 못하면 640×1386으로 낮춤 |
| 홈·최근 앱·앱 찾기 | JoyridePlus, skyphone, [officalyield/joyride](https://github.com/officalyield/joyride) | 단축키로 이어 줌. 앱 찾기 창은 새로 만듦 |
| 실패를 더 정확히 알리기 | skyphone, freefall | 이미 있는 말(`stale_context`, `invalid_command`)만 쓰되 까닭을 바르게 가름 |
| 건너뛴 뒤 새 화면 바로 보내기 | [auvlo](https://github.com/mariepop13/auvlo) | 키 프레임까지 이어 줌 |
| 화면을 찍은 순간의 창 번호 붙이기 | [hichang4u/joyride](https://github.com/hichang4u/joyride) | 화소 격자와 함께 붙여, 누를 자리가 그대로인지까지 봄 |
| 갤럭시 마이크 설정 | hichang4u/joyride | `VOICE_RECOGNITION` 입력 |
| 스크롤이 움직인 거리 맞추기 | skyphone | 관성을 없애고 끝을 천천히 그음 |
| 잠깐 끊긴 연결 견디기 | skyphone | 15초까지 기다림 |
| 끌기와 웹 입력칸의 Enter | JoyridePlus | 새로 씀 |
| 통화 견디기, 결과 묶어 보내기, 결과의 시각, 가린 화면의 어두운 그림, 확인 창, 글로 시키기, 끌기로 길게 누르기, 자판 피하기 | [mobile-dive](https://github.com/PallavAg/mobile-dive)(Apache-2.0) | 아래에 따로 적음. 코드는 옮기지 않고 새로 씀 |
| 알림의 멈추기·마이크 단추 | JoyridePlus, [arter97/joyride](https://github.com/arter97/joyride) | 넣음 |

연속으로 누르기는 mobilerun-portal에서 필요성을 알았지만 AGPL이라 코드를 옮기지 않고 다른 방법(화소 비교)으로 새로 만들었습니다.

## Mobile Dive와 openai-live-esp32

2026-12-26에 두 저장소의 코드를 처음부터 끝까지 다시 읽었습니다. [Mobile Dive](https://mobile-dive.web.app/)는 같은 서버를 쓰는 iOS 앱이고 실통화 기록(`Docs/Checks.md`)을 남겼습니다. [openai-live-esp32](https://github.com/openai/openai-live-esp32)는 OpenAI가 공개 실시간 API를 작은 기기에 붙인 예제입니다. 둘 다 Apache-2.0이고, 코드는 옮기지 않았습니다.

| 배운 것 | 전에는 | 이제 |
| --- | --- | --- |
| 통화 중 오류는 대개 메시지 하나를 거절하는 뜻이다 | 오류 하나에 끝남 | 묶음만 버리고 이어 감 |
| 서버는 결과가 46개인 메시지와 너무 붙은 메시지를 거절한다 | 결과마다 곧바로 따로 보냄 | 25ms 넘게 띄우고 16개까지 묶음 |
| 결과에 세션이 시작된 뒤의 마이크로초를 붙인다 | 붙이겠다고 약속만 함 | 그림과 같은 시계로 붙임 |
| 새 그림이 54초 없으면 서버가 끊는다 | 비밀번호 칸에서 그림이 멈춤 | 15초마다 어두운 그림 |
| 확인 요청은 사람이 답한다 | 늘 거절 | 허용과 허용 안 함 |
| 글도 말처럼 받는다 | 보낼 길이 없음 | 상태 글 → 글로 쓰기 |
| `drag`와 `release`만 오면 길게 누르기다 | 짧게 눌러 항목이 열림 | 길게 누름 |
| 자판 위에서 시작한 스크롤은 헛돈다 | 글자가 입력됨 | 자판 위쪽에서 움직임 |
| 화면 공유를 묻는 동안 연결을 준비한다(두 저장소) | 허락한 뒤에 시작 | 미리 준비 |
| 끝낼 때 서버에 알린다(esp32) | 모델이 끝낼 때만 | 사용자가 끝낼 때도 |

넣지 않은 것: 대화 기억을 서버와 주고받기(형식이 확인되지 않음), 끊긴 통화 다시 걸기(휴대폰에서 재야 함), 다른 모델과 음성 합성, esp32의 영상·전원 설정(기기가 달라 맞지 않음).

## 가져오지 않은 것

- **비밀번호·권한 창 막기를 풀거나 `computer.confirm`을 저절로 승인하기**: 결제나 권한 허용이 모르는 사이에 이루어질 수 있습니다.
- **`platform: "android"`**: freefall의 기록에 따르면 서버가 거절합니다. `macos`를 그대로 두고 안내문으로 바로잡았습니다.
- **늘 듣는 호출어, 여러 모델 지원**: 전력을 쓰고 이번 목표와 멉니다.
- **함수 도구(`session.tools`)**: 서버가 받는 조건이 분명하지 않습니다. 실제 계정으로 확인한 뒤에 정할 일로 남겼습니다.
- **AGPL·GPL·라이선스 없는 저장소의 코드**: mobilerun-portal, dsh-Go, spacejump, momoding, DeftHand, droid, phonedive, kevinjosethomas/skydive에서는 코드를 옮기지 않았습니다.

## 살펴본 저장소

| 저장소 | 라이선스 | 원본과의 관계 |
| --- | --- | --- |
| colonelpanic8/freefall | MIT | 독립 구현(리눅스·윈도·안드로이드) |
| kirankunigiri/JoyridePlus | MIT | 포크 |
| qybaihe/skyphone | MIT | 독립 |
| chrispalla129/couchdive | MIT | TV용 포크 |
| hichang4u, arter97, Orveqon, officalyield, Z5GIT의 joyride | MIT | 포크 |
| mariepop13/auvlo, rlaope/ogdive | MIT | 포크 |
| joungminsung/OpenPhoneUse | MIT | 독립 |
| dafaaifiando/skydive-fold | MIT | 삼성 폴드용 |
| TKasperczyk/jarvis-arc, aezizhu/skydive-reverse-engineering, leezhuuuuu/Skydive-Research | MIT | 규약 분석 문서 |
| LarryWg/freedive, PycKamil/skyfall, OpenGCUA/SkyBridge | MIT | 다른 모델이나 다른 규약. 대강만 봄 |
| JuanQuenga/skydive-ios, PallavAg/mobile-dive | Apache-2.0 | iOS |
| openai/openai-live-esp32 | Apache-2.0 | 공개 실시간 API 예제 |
| chongyangzhang92-hub/codex-go, ybblab/Droidance | Apache-2.0 | joyride에서 나옴 |
| MiG-NJU/MiniSkydive, nanocodexyz/nanocode, wr-web/openskydive | Apache-2.0 | 다른 모델이나 다른 규약. 대강만 봄 |
| droidrun/mobilerun-portal, ccch1mneyyy/dsh-Go, ManiraM-1/spacejump | AGPL-3.0 | 독립 |
| 1zhangyy1/momoding, Joker-x-dev/DeftHand, AlexanderDetkov/droid | GPL-3.0 | joyride에서 나왔거나 독립 |
| tamtom/phonedive, kevinjosethomas/skydive | 없음 | 독립 |

목록 정보만 보고 코드는 확인하지 않은 저장소도 40곳 남짓 있습니다(skytaps, freepilot-live, opendive, PocketDive, MOBIDIVE, DroidSky, tapdive 등). 그래서 "모든 저장소"를 다 읽었다고는 말할 수 없습니다.
