# Changelog

## 0.2.0 (개인용)

원본 0.1.27에서 갈라져 나왔습니다.

- 앱 이름을 Autofriend로 바꿨습니다. 모델도 자기 이름을 알아서 “오토프렌드”라고 부르면 자기를 부르는 줄 압니다.
- 화면을 나누어 두 앱에서 함께 일합니다. 칸마다 커서가 하나씩 있고, 한쪽이 답을 기다리는 동안 다른 쪽이 움직입니다. 쓰던 앱에서 이어서 나누고, 하나면 충분할 때 다시 하나로 돌아갑니다. Android가 한 화면에 둘까지만 나누므로 커서도 둘까지입니다.
- “커서를 빨간 하트로 바꿔 줘”처럼 말로 커서를 바꿉니다.
- 커서가 자막이나 방금 쓴 글을 가리면 비켜섭니다.
- 일하는 동안에는 화면 자판이 올라오지 않고, 글자는 칸에 바로 들어갑니다. 1.5초 쉬거나 손가락이 닿으면 자판이 평소처럼 나옵니다. 비밀번호 칸에서도 나옵니다.
- 앱 찾기 창이 커서 바꾸기와 나란히 열기를 알아보고, 누르면 무엇을 하는지 보여 줍니다.
- 목록의 스크롤 막대가 나타났다 사라지는 것을 화면이 바뀐 것으로 보지 않습니다.
- 비슷한 줄이 이어진 목록이 한 줄 밀렸을 때, 자리 모양이 같아도 다른 줄로 알아보고 누르지 않습니다.
- 커서를 움직일 때 화면 전체를 다시 그리지 않습니다.
- 휴대폰이라는 사실과 할 수 있는 동작을 모델에게 알리고, 생각 깊이를 빠르게·보통·깊게 가운데 고르게 했습니다.
- 갤럭시 S24+가 쓰지 않는 32비트 라이브러리를 뺐습니다. 배포용 APK가 21.8MB에서 14.4MB로 줄었습니다.
- 화면을 960×2080으로 보냅니다. 멈춘 화면은 1초에 한 장만 보냅니다.
- `cmd+space`(앱 찾기), `cmd+l`(주소창), `cmd+tab`(최근 앱), 홈, 뒤로, 화면 넘기기 단축키가 됩니다.
- 겹쳐 온 묶음을 차례로 끝까지 합니다. 누르기 직전에 그 자리의 화소를 확인합니다. 폰이 바빠 화면이 늦게 바뀌면 그만큼 더 기다린 뒤 확인합니다.
- 스크롤이 시킨 만큼만 움직이고, 작은 스크롤이 누르기로 바뀌지 않습니다.
- 맨 위나 맨 아래로 보내면 끝에 닿았는지 화면을 견주어 확인합니다.
- 파일 앱과 파일 고르기 화면에서 누르기와 길게 누르기가 됩니다. 원본에서는 되지 않았습니다.
- 앱을 다른 이름으로도 찾습니다. ‘연락처’로 ‘주소록’을, ‘문자’로 ‘메시지’를 엽니다.
- 모르는 명령이 오면 그 뒤에 이어진 누르기도 하지 않습니다.
- 잠깐 끊긴 연결은 15초까지 기다립니다.
- 서버의 오류 하나에 통화가 끝나지 않습니다. 계획을 버리고 새 화면을 보냅니다. 사용량이 다했거나 로그인이 끝난 때, 오류만 12번 이어진 때에는 끝냅니다.
- 결과를 25ms 넘게 띄우고, 몰리면 한 번에 16개까지 묶어 보냅니다. 결과마다 그림과 같은 시계의 시각을 붙입니다.
- 비밀번호 칸처럼 가린 화면이 이어지면 15초마다 어두운 그림을 보내 연결을 지킵니다.
- 모델이 허락을 청하면(`computer.confirm`) 허용할지 묻습니다. 전에는 늘 거절했습니다.
- 사용하는 동안 뜨던 창을 없앴습니다. 화면에는 커서와 상태 글만 남습니다. 인사와 연결 말풍선, 하는 일을 설명하는 말풍선, 앱 찾기 창이 나오지 않습니다. 앱 찾기 창은 모델이 이름만 넣고 멈출 때만 작게 나옵니다.
- 자막을 더 작은 글씨와 반투명한 바탕으로 바꾸고, 커서 옆에서 앱의 글을 가장 덜 가리는 곳에 띄웁니다. 화면을 만지면 바로 사라집니다.
- 모델이 화면에 그리는 선이 손으로 긋듯 나타납니다. 꺾인 점 몇 개로 보낸 고리도 둥글게 그립니다. 그림은 8초쯤 뒤, 다음 동작이나 스크롤 뒤, 화면을 만진 때에 사라집니다. 전에는 지우라는 명령이 올 때까지 남았습니다.
- 시킨 일은 다시 묻지 않고 끝까지 하도록 안내합니다. 시키지 않은 결제나 전송만 한 줄로 묻습니다.
- 알림 창과 빠른 설정을 여는 단축키를 더했습니다.
- 자판이 떠 있을 때 화면 아래쪽을 스크롤하면 글자가 입력되던 문제를 고쳤습니다.
- 움직이지 않은 끌기는 길게 누르기가 됩니다.
- 화면 공유를 묻는 동안 연결을 미리 준비합니다.
- 10분이면 끝나던 것을, 3분 동안 쓰지 않으면 끝나고 쓰는 동안에는 30분까지 가게 했습니다.
- 끝낼 때 서버에도 알립니다.
- 모든 글을 한국어로 옮겼습니다. 상태를 글자로 보이고, 오류마다 까닭과 다음에 할 일을 알립니다.
- 측면 버튼으로 시작하고 끝낼 수 있습니다. 방법은 설정의 ‘측면 버튼으로 시작하기’에 있습니다.
- 어느 앱에서든 화면 맨 위의 상태 글을 누르면 끝나고, 길게 누르면 마이크가 꺼지거나 켜집니다.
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
