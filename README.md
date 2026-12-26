# TG Cast for Android

Android 스마트폰·태블릿의 화면을 **USB 케이블로 DJI Goggles 3에 전송**하고, 고글에 설치된
[tinkerglass](https://github.com/tinkerglass-org/tinkerglass) 모드를 관리하는 비공식 Android 앱입니다.
tinkerglass의 **PC Display** 모드(고글 쪽 하드웨어 디코더)와 **제어 프로토콜**을 웹앱 없이
네이티브(Kotlin)로 사용합니다.

> **실험적 소프트웨어입니다. 비행 중에는 절대 사용하지 마세요.** DJI 및 tinkerglass 프로젝트와 무관하며
> 승인받지 않았습니다. 고글 펌웨어 `01.00.1600`에서만 tinkerglass가 검증되어 있습니다.

## 동작 방식

```
Android 화면 ─MediaProjection─► 가상 디스플레이 1920×1080 ─► MediaCodec 하드웨어 H.264/H.265
   ─► eyepiece 브리지 프로토콜 v4 ─► 링크 스트림(채널 1-255) ─► USB OTG (tinkerglass 링크 인터페이스 ff/54/01)
   ─► core.link ─► pcdisplay_bridge (run/pcdisplay/stream.sock) ─► VC8000D 하드웨어 디코딩 ─► 고글 화면
고글 머리 방향(Pose) ◄──────────────── 같은 스트림으로 회신
```

1. 앱이 USB로 고글을 찾고(VID 2CA3, PID 0020) 비어 있는 가장 낮은 번호의 tinkerglass **링크 인터페이스**를 점유해
   제어 프로토콜 **V2**로 연결합니다(Hello/Welcome).
2. 전송을 시작하면 `Launch`로 고글의 PC Display 브리지를 세션 모드(`-1`)로 실행하고, 그 pid로 `StreamOpen("pcdisplay")`을 보내
   같은 연결 안에 스트림 채널을 엽니다(웹앱의 PC Display 패널과 같은 방식, ADB 불필요).
3. 스트림으로 Info → Configure → 영상 순서로 보내고, 중지하면 `Quit`을 보내 고글 UI를 되돌립니다.

## 요구 사항

| 항목 | 내용 |
|---|---|
| Android | 8.0(API 26) 이상, **USB 호스트(OTG) 지원** 기기 |
| 연결 | USB-C ↔ USB-C 데이터 케이블(OTG). 충전 전용 케이블은 안 됩니다 |
| 고글 | DJI Goggles 3, **tinkerglass 0.5.0 이후 버전(제어 프로토콜 V2, USB 링크 인터페이스 구성)** + PC Display 모드 0.6.0 이상, 전원 켠 뒤 모드 실행 중(tinkerglass USB 모드). tinkerglass 0.5.0 이하는 TG Cast 0.2.0을 쓰거나 고글을 업데이트하세요 |
| 인코더 | 1920×1080 H.264 하드웨어 인코더(대부분의 기기). H.265는 기기가 지원할 때만 |

tinkerglass 설치·업데이트는 이 앱에서 할 수 없습니다. PC의 Chrome/Edge에서 [tinkerglass 웹앱](https://tinkerglass.org/app/)으로 설치하세요.

## 기능과 웹앱 대응

| tinkerglass 웹앱 기능 | 이 앱 | 비고 |
|---|---|---|
| 연결(WebUSB) | ✅ USB 호스트 API | 권한 요청, 꽂으면 앱 자동 제안, 분리 감지, 자동 재연결 |
| PC Display 화면 전송 | ✅ 네이티브 구현 | MediaProjection + MediaCodec, 비트레이트·fps·코덱·키프레임 간격 설정, 전송 통계(fps, Mbps, 지연, 드롭) |
| 헤드 트래킹 | ✅ 수신·표시·정면 재설정 | Android에는 opentrack 출력 없음 |
| 상태(Overview) | ✅ | 버전, 세션, 상태 점검, tgd 상세 JSON |
| 설치된 앱 실행 | ✅ | 고글 메뉴 탭과 같은 Launch |
| 모드별 설정 | ✅ mod.json(매니페스트) 기반 편집기 | 모든 모드의 bool/int/enum/string 설정, 도움말, 비밀번호 필드, 조건부 필드(when), 저장 후 필요 시 UI 재시작, 다른 곳에서 바뀌면 자동 갱신 |
| 로그 | ✅ | tinkerglass, PC Display, Screen Cast, Network 로그 보기·공유 |
| UI 재시작·재부팅·전원 끄기, 저장 공간 | ✅ | 확인 대화상자 후 실행 |
| 설치 / Try / 업데이트 / 제거·원상복구 | ❌ | ADB-over-DUML 설치 엔진(tgd 계획·서명 검증) 이식 필요 |
| 마켓플레이스·저장소 추가·서명(attestation) 검증 | ❌ | 위와 같음 |
| 펌웨어 확인, 개발자 터미널, 원격 화면 | ❌ | ADB 셸 필요 |
| Screen Cast 뷰어(고글→기기), 배경 이미지·OSD 폰트 업로드 | ❌ | 다음 단계 |
| 오프라인 PWA | 해당 없음 | 앱 자체가 오프라인 동작 |

## 빌드

개발 환경: JDK 17 이상(21에서 확인), Android SDK Platform 35 + Build-Tools 35.0.0, 인터넷(Gradle·Maven 의존성).
Gradle은 래퍼(`gradlew`, 8.14.3)가 내려받습니다. Android Studio(Ladybug 이상)에서 폴더를 열어도 됩니다.

```sh
echo "sdk.dir=$ANDROID_HOME" > local.properties     # Windows: sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
./gradlew :app:assembleRelease                        # → app/build/outputs/apk/release/app-release.apk
./gradlew :app:assembleDebug                          # → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest                      # 단위 테스트 (아래)
```

release APK는 바로 설치할 수 있도록 **디버그 키로 서명**됩니다. 배포하려면 자신의 키로 서명하세요
(`app/build.gradle.kts`의 `signingConfig`, 또는 `apksigner sign --ks my.jks app-release.apk`).

### 테스트

| 테스트 | 내용 |
|---|---|
| `ControlProtocolTest` | 손으로 작성한 제어 프로토콜 인코딩이 tinkerglass 자체 ts-proto 코드의 결과와 **바이트 단위로 일치**하는지, 응답·이벤트 디코딩 (벡터: `tools/control-vectors.ts`로 생성) |
| `LinkInteropTest` | 고글의 실제 core.link(링크 서버, `--socket`)와 PC Display 브리지를 PC용으로 빌드해 연결: Hello/Welcome V2, 상태·설정·매니페스트·파일 읽기, `StreamOpen`(pid)으로 스트림을 열고 영상 60프레임 전송, 프레임 보고 수신, Quit 후 브리지 종료와 StreamClosed 확인. `LINK_BIN`·`HOST_BRIDGE`가 없으면 건너뜀 |
| `ManifestSettingsTest` | 매니페스트의 설정(기본값 저장 형식, 범위, 도움말, 비밀번호, when 조건) 해석 |
| `BridgeSessionTest` | 고글의 실제 `pcdisplay_bridge` C 코드를 PC용으로 빌드(널 디코더)해 TCP로 연결, 핸드셰이크·영상 전송·통계·Quit 후 종료까지 확인. `HOST_BRIDGE` 환경 변수가 없으면 건너뜀 |
| `ScreenSizesTest` | Robolectric으로 화면을 휴대폰·태블릿, 세로·가로 크기에서 그려 주요 버튼 존재 확인, `app/build/screens/*.png` 저장 |

```sh
# 고글 브리지 상호운용 테스트 (Linux, gcc, tinkerglass 체크아웃 필요)
bash tinkerglass/mods/pcdisplay/bridge/tests/run.sh /tmp/hb
# core.link 호스트 빌드 (tinkerglass에서 pnpm install 후)
npx tsx -e 'import {buildHostLink} from "./device/runtime/tgd/test/hostbuild.ts"; buildHostLink(process.cwd(), "/tmp/hb/tinkerglass_link")'
sudo apt install socat
LINK_BIN=/tmp/hb/tinkerglass_link HOST_BRIDGE=/tmp/hb/pcdisplay_bridge_host ./gradlew :app:testDebugUnitTest
# 제어 프로토콜 벡터 다시 만들기 (Node 24, tinkerglass에서 pnpm install 후)
ln -s /path/to/tinkerglass tools/tinkerglass && npx tsx tools/control-vectors.ts > app/src/test/resources/control-vectors.json
```

## 설치와 사용

1. APK를 기기로 옮겨 설치합니다(설정에서 "출처를 알 수 없는 앱" 허용), 또는 `adb install app-release.apk`.
2. 고글 전원을 켜고 tinkerglass 모드가 시작될 때까지 기다린 뒤 USB-C 케이블로 기기에 연결합니다.
3. "TG Cast로 열기" 또는 USB 권한 요청이 뜨면 **허용**합니다.
4. **화면 전송** 탭에서 품질을 고른 뒤 **전송 시작** → 화면 캡처 동의 → 고글에 기기 화면이 표시됩니다.
5. **전송 중지**(또는 알림·고글의 Back 버튼)로 끝내면 고글 UI가 돌아옵니다.

팁: 고글 패널은 16:9이므로 기기를 **가로**로 두면 화면이 크게 보입니다. 세로 화면은 가운데에 좁게 표시됩니다.

## 변경 내역

- **0.3.0**: tinkerglass 업데이트(0.5.0 이후)에 맞춰 다시 만듦. 고글의 USB 구성이 바뀌어(별도 video 인터페이스가 없어지고 동일한 링크
  인터페이스 2개) 이전 앱이 "tinkerglass USB 모드가 아님"으로 멈추던 문제 해결. 제어 프로토콜 V2(채널이 있는 프레임, 새 상태·저장 공간 형식,
  설정은 모드 매니페스트에서), 영상은 링크 스트림(Launch의 pid로 StreamOpen)으로 전송. 설정 화면에 도움말·비밀번호·조건부 필드 표시,
  시스템 화면에 배터리·설치된 모드 등 표시, 세션 재시작 뒤 자동 재연결을 30초까지 반복. 구버전 tinkerglass에는 업데이트 안내.
- **0.2.0**: 한국어/영어 언어 설정 추가. **정보** 탭 맨 위 "언어 / Language"에서 시스템 기본·한국어·English를 고르면 앱을 다시 시작하지
  않아도 모든 화면·알림·오류 메시지·연결 기록이 바로 바뀝니다. 시스템 기본은 휴대폰 언어가 한국어면 한국어, 그 밖에는 영어. 선택은 저장됩니다.
- **0.1.5**: 전송 시작 직후나 다른 창으로 넘어갈 때 "USB 쓰기 실패 (video)"로 바로 끊기던 문제 수정. 영상을 최대 1 MB 한 번의 USB 전송으로
  보냈는데, 커널이 그만큼의 연속 메모리를 한 번에 잡지 못하면(시스템이 바쁠 때, 다른 창이 앞에 올 때) 전송이 즉시 거부되었습니다.
  이제 16 KB 단위로 나눠 보내고, 즉시 거부된 전송은 잠깐 뒤 다시 시도합니다. 시작 후 8초 안에 끊기면 자동 재연결 설정과 관계없이 2번까지 다시 시도.
- **0.1.4**: 다른 창에 포커스가 가면 "USB 쓰기 실패 (video)"로 끊기던 문제 수정. 고글 브리지는 앱이 0.5초 안에 상태 메시지(프레임 보고·머리 방향)를
  받아 가지 않으면 세션을 끊는데, 앱은 읽기 요청을 한 번에 하나만 걸어 두어 다른 창이 앞에 오면 읽기가 늦어졌습니다. 이제 인터페이스마다
  읽기 요청 8개를 항상 걸어 두어 앱 스레드가 늦어도 커널이 데이터를 받아 두고, USB·인코더 스레드를 높은 우선순위로 실행합니다.
  그래도 끊기면 2초 안에 감지해 자동으로 다시 연결합니다.
- **0.1.3**: 진단 강화. 전송을 시작해도 기록이 지워지지 않고, 모든 줄에 시각이 붙으며, 앱 창 포커스·전환과 5초마다 전송 상태(fps·Mbps·지연·버린 프레임)를 기록.
- **0.1.2**: 다른 창에 포커스가 가면 USB 연결이 끊기던 문제 수정. 고글에서 받는 데이터를 0.25초 제한시간의 동기 읽기(bulkTransfer)로
  읽었는데, 제한시간에 걸려 취소되는 순간 도착 중이던 바이트가 사라져 스트림이 깨지고 연결이 끊긴 것으로 처리되었습니다(다른 창이
  포커스를 가져가 앱의 읽기 스레드가 늦어질 때 잘 발생). 이제 각 인터페이스에 항상 비동기 읽기 요청(UsbRequest)을 걸어 두고 취소하지
  않으므로 데이터가 사라지지 않습니다. 쓰기 제한시간 3초→5초. 화면 전송 탭에 시각이 찍힌 '연결·전송 기록'과 '기록 공유' 추가.
- **0.1.1**: 전송 중 다른 앱으로 넘어가면 끊기던 문제 수정. Android 14 이상에서 화면 공유 창에 '전체 화면'만 표시하고
  (기존에는 '앱 하나'를 고르면 TG Cast 화면만 공유되어 다른 앱으로 가면 고글 화면이 끊김), 전송 중 CPU 잠금(wake lock) 유지,
  배터리 최적화 해제 바로가기, Android가 공유를 끝내면 알림에서 '다시 시작', 알림에 '전송 중지' 추가.
- **0.1.0**: 첫 버전.

## 문제 해결

| 증상 | 해결 |
|---|---|
| "고글이 연결되지 않음" | OTG 지원 기기인지, 데이터 케이블인지 확인. 다른 케이블·포트로 시도 |
| "tinkerglass USB 모드가 아님" | 고글에 tinkerglass가 설치되어 모드가 실행 중이어야 합니다. 고글을 재부팅하고 홈 화면이 뜬 뒤 다시 연결 |
| "USB 권한이 거부됨" | **다시 연결**을 누르고 허용. 기본 앱으로 지정하면 다음부터 묻지 않음 |
| "인터페이스를 점유할 수 없습니다" | 같은 고글을 쓰는 다른 앱을 닫거나 케이블을 다시 꽂기 |
| "브리지 프로토콜 X, 이 앱은 4" | 고글의 tinkerglass/PC Display를 최신으로 업데이트 |
| "제어 프로토콜 v1을 씁니다" | 고글의 tinkerglass가 0.5.0 이하입니다. 웹앱으로 최신 tinkerglass로 업데이트하세요 |
| "링크 인터페이스가 모두 사용 중" | PC의 웹앱·eyepiece-pc 등 고글에 연결된 다른 프로그램을 닫거나 USB를 다시 꽂기 |
| "브리지가 이미 다른 화면을 표시 중" | 고글 메뉴에서 시작한 PC Display를 Back으로 닫고 다시 시도 |
| 화면이 끊기거나 버린 프레임이 많음 | 비트레이트를 낮추거나 30 fps 선택, 다른 케이블 사용 |
| 케이블이 빠짐 | 자동 재연결이 켜져 있으면 2분 안에 다시 꽂을 때 이어서 전송(화면 캡처 재동의 불필요) |
| 다른 앱·창으로 넘어가면 끊김 | 0.1.2로 업데이트. 화면 공유 창에서 '전체 화면' 선택, 이 앱의 배터리 최적화 해제. 그래도 끊기면 '연결·전송 기록'을 '기록 공유'로 보내 주세요 |
| 로그를 읽지 못함 | 고글 제어 링크(dji_services 도메인)가 해당 파일 읽기 권한이 없을 수 있습니다. 웹앱의 Logs를 사용 |

## 호환성과 한계

- **고글에 크기 조절 기능이 없어** 스트림은 항상 1920×1080입니다. 품질은 비트레이트·fps로 조절합니다.
- 일부 기기의 인코더는 1080p 60fps를 지원하지 않거나 CBR 모드가 없습니다. 이때 30 fps로 낮추세요.
- Android 14 이상에서는 전송할 때마다 화면 캡처 동의가 필요합니다(시스템 정책). 이 앱은 '전체 화면' 공유만 요청합니다.
- 보안 화면(FLAG_SECURE: 은행 앱, DRM 영상 등)은 검은 화면으로 전송됩니다.
- USB OTG로 고글에 전원을 공급하지는 않습니다. 고글 배터리를 사용합니다.
- iPhone/iPad는 지원하지 않습니다(iOS에서 범용 USB 장치 접근 불가).
- 화면 문구는 한국어와 영어를 지원합니다(정보 탭에서 선택). 언어를 바꾸기 전에 이미 기록된 '연결·전송 기록' 줄은 원래 언어로 남습니다.



`local.properties`와 `build/`는 `.gitignore`로 제외됩니다. AGPL에 따라 공개 저장소로 소스를 제공하세요.

## 라이선스

AGPL-3.0-or-later ([LICENSE](LICENSE)). tinkerglass의 프로토콜 정의와 동작을 옮겨 왔으므로 그 조건을 따릅니다.
[NOTICE](NOTICE)의 표기("toolya — https://toolya.dev" 포함)를 앱의 정보 화면과 배포물에 유지해야 합니다.
