# ad-blocker-mobile

루팅 없이 Android 기기 전체에서 앱·게임 안의 광고(AdMob 등)와 웹페이지 광고를 막는 앱.

| 꺼짐 | 켜짐 | 알림 |
|---|---|---|
| ![꺼짐](docs/screen-off.png) | ![켜짐](docs/screen-on.png) | ![알림](docs/screen-notification.png) |

## 동작 방식

기기 안에서만 도는 VPN(`VpnService`)을 만들어 **DNS 요청만** 받는다. 차단 목록에 있는 도메인은
빈 주소(`0.0.0.0`, `::`)로 직접 응답하고, 나머지는 현재 네트워크(Wi-Fi, 모바일)의 DNS 서버로
그대로 넘긴다. DNS 외의 트래픽은 VPN을 지나지 않으며, 외부 서버로 보내는 데이터도 없다.

차단 목록은 두 가지다.

- 기본 목록: 앱에 들어 있는 광고 전용 도메인(`doubleclick.net` 등). 하위 도메인까지 막는다.
- 전체 목록: 처음 켤 때 [StevenBlack/hosts](https://github.com/StevenBlack/hosts)에서 내려받는다.
  적힌 호스트 이름만 그대로 막는다. "차단 목록 업데이트" 버튼으로 다시 받는다.

## 막지 못하는 것

- YouTube 광고, Play 스토어 안의 추천 광고: 광고와 콘텐츠가 같은 도메인에서 내려온다.
- 기기의 **비공개 DNS**(설정 → 네트워크 → 비공개 DNS)에 호스트 이름이 지정돼 있거나 브라우저의
  **보안 DNS**가 켜져 있으면 DNS 요청이 이 앱을 거치지 않는다. "자동" 또는 "사용 안 함"으로 둔다.
  비공개 DNS는 앱 화면에 경고가 뜬다(`docs/screen-private-dns.png`).
- 다른 VPN 앱과 동시에 쓸 수 없다(Android는 VPN을 하나만 허용).
- 시스템 설정의 **"VPN 없는 연결 차단"**과 함께 쓰면 인터넷이 끊긴다. 이 앱은 DNS만 VPN으로
  받으므로 나머지 통신이 "VPN 밖"으로 분류된다. 연결 유지 VPN만 켜고 이 옵션은 끈다.
- 차단 목록에 없는 이름이 CNAME으로 광고 서버를 가리키는 경우.

## 알려진 한계

- DNS over TCP는 처리하지 않는다. 4096바이트를 넘는 UDP 응답도 잘린다. 일반 조회에는 드물다.
- Wi-Fi와 모바일 데이터가 동시에 연결돼 있으면 두 쪽의 DNS 서버를 순서대로 시도한다. 앞쪽
  서버가 응답하지 않으면 조회가 서버당 최대 3초 늦어진다.
- 목록을 내려받는 중에 화면을 회전하면 버튼의 "내려받는 중" 표시가 풀린다(내려받기는 계속된다).

## 빌드와 설치

JDK 17과 Android SDK(플랫폼 35)가 필요하다. `JAVA_HOME`과 `ANDROID_HOME`을 설정한 뒤:

```
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Play 스토어 정책상 이런 앱은 스토어에 올릴 수 없어 APK를 직접 설치한다.
앱을 열고 "차단 시작"을 누르면 처음 한 번 시스템의 VPN 연결 동의 창이 뜬다.

## 구조

| 파일 | 역할 |
|---|---|
| `AdVpnService.kt` | VPN 생성, DNS 요청 읽기, 차단 또는 전달 |
| `DnsPacket.kt` | IPv4/UDP/DNS 패킷 해석과 응답 생성 |
| `Blocklist.kt` | 차단 판정, hosts 파일 해석 |
| `BlocklistStore.kt` | 전체 목록 내려받기와 저장 |
| `Stats.kt` | 화면에 보여 줄 건수와 최근 차단 기록 |
| `MainActivity.kt` | 화면 |
