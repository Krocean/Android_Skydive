# Changelog

## 0.2.0 (개인용)

원본 0.1.27에서 갈라져 나왔습니다.

- 휴대폰이라는 사실과 할 수 있는 동작을 모델에게 알리고, 생각 깊이를 빠르게·보통·깊게 가운데 고르게 했습니다.
- 화면을 960×2080으로 보냅니다. 멈춘 화면은 1초에 한 장만 보냅니다.
- `cmd+space`(앱 찾기), `cmd+l`(주소창), `cmd+tab`(최근 앱), 홈, 뒤로, 화면 넘기기 단축키가 됩니다.
- 겹쳐 온 묶음을 차례로 끝까지 합니다. 누르기 직전에 그 자리의 화소를 확인합니다.
- 스크롤이 시킨 만큼만 움직이고, 작은 스크롤이 누르기로 바뀌지 않습니다.
- 맨 위나 맨 아래로 보내면 끝에 닿았는지 화면을 견주어 확인합니다.
- 파일 앱과 파일 고르기 화면에서 누르기와 길게 누르기가 됩니다. 원본에서는 되지 않았습니다.
- 앱을 다른 이름으로도 찾습니다. ‘연락처’로 ‘주소록’을, ‘문자’로 ‘메시지’를 엽니다.
- 모르는 명령이 오면 그 뒤에 이어진 누르기도 하지 않습니다.
- 잠깐 끊긴 연결은 15초까지 기다립니다.
- 모든 글을 한국어로 옮겼습니다. 상태를 글자로 보이고, 오류마다 까닭과 다음에 할 일을 알립니다.
- 측면 버튼으로 시작하고 끝낼 수 있습니다. 방법은 설정의 ‘측면 버튼으로 시작하기’에 있습니다.
- 화면 맨 위의 상태 글을 누르면 어느 앱에서든 마이크를 끄거나 끝낼 수 있습니다.
- 로그인이 풀린 때를 인터넷 문제로 잘못 알리던 것을 고쳤습니다.
- 커서를 줄이고, 멈추면 정말 멈추게 했습니다.
- 앱 아이콘, 홈, 사용 중 화면, 설정, 로그인 화면을 새로 만들었습니다. 점 세 개 메뉴 대신 설정 화면이 있습니다.
- 커서의 모양, 색, 크기, 누를 때 효과를 고를 수 있습니다. 내 사진도 커서로 쓸 수 있습니다. 사진은 앱 안에 저장하지만, 사용하는 동안에는 화면에 보이는 커서로서 화면과 함께 전송됩니다.
- 웹페이지의 비밀번호 칸에 초점이 있어도 화면이 나가던 문제를 고쳤습니다. 원본에도 있던 문제입니다.
- 설정에서 알림을 허용하면 알림에서 끝내거나 마이크를 끌 수 있습니다. 허용하지 않으면 알림 권한을 묻지 않습니다.

## 0.1.27

- Install the same APK on 32-bit and 64-bit ARM phones running Android 13 or later.
- Pens and captions now use Skydive’s desktop color palette. Orange and pink no longer appear blue.

## 0.1.26

- Choose **••• → Mute microphone** while connecting or during a session. Screen sharing and control continue while muted.
- Show “Skydive usage limit reached” when the service reports a usage limit.
- Fix a disconnect that could happen when the video encoder delivered two frames in the same millisecond.

## 0.1.25

- Switch ChatGPT accounts or workspaces from the **•••** menu. Joyride now sends
  the selected workspace ID when starting a Skydive session, if available.

- Show an English Galaxy walkthrough only in the existing help video area after returning
  from Accessibility with the service off. Keep Joy and the app icons on the introduction
  and retry screens. Allow a direct return to Accessibility if no restriction warning appeared.
- Label debug builds **Joyride Dev** and their accessibility service **Joyride Controls (Dev)**.
- Match the Galaxy menu icons, adjacent rows and spacing to Android 13–17 examples.
  Scroll to Installed apps and center the animated highlight on each target.
