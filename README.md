# <img src="docs/icon.png" width="40" height="40" align="absmiddle" alt=""> 내 Joyride

OpenAI Skydive를 안드로이드로 옮긴 [Joyride](https://github.com/fundotinc/joyride) 0.1.27을 갤럭시 S24+에 맞게 고친 개인용 판입니다. 말하면 화면을 보고 대신 누르고, 밀고, 씁니다.

![홈, 사용 중, 커서 꾸미기, 설정 화면](docs/screens.webp)

쓰려면 ChatGPT Pro 계정과 안드로이드 13 이상이 필요합니다. 쓰는 동안 화면과 마이크 소리가 OpenAI로 전송됩니다.

## 설치

1. 배포 페이지에서 `joyride.apk`를 받아 휴대폰에 설치합니다. 원본 Joyride와 따로 설치되므로 원본을 지우지 않아도 됩니다.
2. **내 Joyride**를 열고 ChatGPT로 로그인합니다.
3. **앱 조작 허용**을 누르고 설정 → 접근성 → 설치된 앱 → **내 Joyride 조작**을 켭니다. 막혀 있으면 앱 정보 → ⋮ → **제한된 설정 허용**을 먼저 누릅니다.
4. **시작**을 누르고 화면 공유를 허락합니다.

원본의 접근성 서비스가 켜져 있으면 끄십시오. 둘이 함께 켜져 있으면 어느 쪽이 화면을 만졌는지 알기 어렵습니다.

## 쓰기

| 하고 싶은 것 | 방법 |
| --- | --- |
| 시작하기 | 앱의 **시작**, 빠른 설정 타일, 홈 화면 위젯, 또는 측면 버튼 |
| 멈추기 | 화면을 직접 만지면 하던 동작이 멈춥니다. 끝내려면 화면 맨 위의 상태 글(**듣는 중**)을 누르고 **끝내기**를 누릅니다 |
| 마이크 끄기 | 상태 글을 누르고 **마이크 끄기**, 또는 앱의 **끝내기** 옆 마이크 단추 |
| 생각 깊이 바꾸기 | 앱 첫 화면의 빠르게·보통·깊게 |
| 커서 꾸미기 | **시작** 옆의 커서를 누릅니다. 모양 6가지와 색, 크기, 누를 때 효과를 고르거나 내 사진을 커서로 씁니다. 사진도 화면의 일부로 전송되니 보여도 되는 것을 고르십시오. 고른 색이 앱의 색이 됩니다 |
| 알림에서 끝내기 | 설정 → **알림에서 끝내기**를 눌러 알림을 허용하면 사용하는 동안 알림에 **끝내기**와 **마이크 끄기**가 나옵니다 |

측면 버튼으로 시작하려면 설정 → 애플리케이션 → 기본 앱 선택 → 디지털 어시스턴트 앱에서 **내 Joyride**를 고르고, 설정 → 유용한 기능 → 측면 버튼에서 길게 누르기를 디지털 어시스턴트로 바꿉니다. One UI 판에 따라 메뉴 이름이 조금 다를 수 있습니다. 한 번 더 부르면 끝납니다.

세션은 10분이 지나면 저절로 끝납니다. 비밀번호 칸, 권한 창, 설치 창, 잠금 화면은 보거나 누르지 않습니다.

## 원본과 달라진 점

- 모델에게 휴대폰이라는 사실과 할 수 있는 동작을 알려 주고, 추론 강도를 고를 수 있습니다.
- 화면을 540×1170 대신 960×2080으로 보내 작은 글자를 읽을 수 있습니다. 멈춘 화면은 1초에 한 장만 보냅니다.
- 컴퓨터 단축키를 휴대폰 동작으로 바꿔 줍니다. 앱 찾기, 주소창, 최근 앱, 홈, 뒤로, 화면 넘기기가 됩니다.
- 명령이 겹쳐 와도 차례로 끝까지 합니다. 누르기 직전에 그 자리의 화소가 모델이 본 것과 같은지 확인하고, 다르면 누르지 않습니다.
- 스크롤이 시킨 만큼만 움직입니다.
- 비밀번호 칸을 자판에게도 물어 가립니다. 접근성만 보던 원본은 웹페이지의 비밀번호 칸에서 화면을 계속 보낼 때가 있었습니다.
- 아이콘과 앱 화면을 새로 그렸고, 커서를 꾸밀 수 있습니다.
- 한국어로 나오고, 듣는 중·일하는 중·멈춤·끊김이 글자로 보입니다. 오류마다 까닭과 다음에 할 일을 알려 줍니다.

측정값은 [docs/measure.md](docs/measure.md), 비슷한 저장소에서 무엇을 가져왔는지는 [docs/similar-projects.md](docs/similar-projects.md), 정한 것과 그 까닭은 [implementation-notes.md](implementation-notes.md)에 있습니다.

## 만들기

JDK 21, Android SDK 37, Build Tools 37 또는 36, Node 24 이상이 필요합니다.

```sh
./gradlew assembleDebug                     # Joyride Dev
./gradlew testDebugUnitTest lintRelease
node --test tests/*.test.mjs
./gradlew connectedDebugAndroidTest         # ANDROID_SERIAL을 먼저 정한다. 접근성은 끈다
```

폴더 이름에 한글이 있으면 `-Pandroid.overridePathCheck=true`를 붙입니다.

배포용은 `SKYDROID_KEY_DIR`이 가리키는 폴더에 `release.p12`(별칭 `skydroid`)와 비밀번호 한 줄이 든 `password`를 두고 `./scripts/release.sh`를 실행합니다. 서명 열쇠는 저장소에 넣지 않습니다.

## 출처

원본은 [fun.inc](https://fun.inc/)가 만든 Joyride이며 [MIT](LICENSE)입니다. 원본 설명은 [docs/original/README.md](docs/original/README.md)에 있습니다. 참고한 다른 MIT 저장소는 [docs/similar-projects.md](docs/similar-projects.md)에 적었습니다. OpenAI와 관계없습니다.
