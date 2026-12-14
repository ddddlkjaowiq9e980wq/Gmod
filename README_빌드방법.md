# Garry's mod(android) — srceng 런처

Steam 로그인 → Garry's Mod(App 4000) 다운로드 → srceng(SDLActivity)으로 실행.
입력은 블루투스 키보드/마우스를 SDL이 그대로 엔진에 전달합니다 (GMod 키 설정 그대로 사용).

## 빌드
1. JDK 17, Android SDK(platform 34), Gradle 8.9+ (또는 Android Studio로 폴더 열기)
2. 네이티브 라이브러리를 예전처럼 `libs/armeabi-v7a/` 에 넣기
   (libSDL2.so, liblauncher.so, libmain.so, libclient.so, libserver.so, libRegal.so, libtierhook.so ...)
3. `gradle assembleDebug` → `build/outputs/apk/debug/GarrysModAndroid-debug.apk`

## 새로 추가된 것 (src/me/nillerusr/gmod/)
- `GmodLauncherActivity` : 메인 화면 (로그인 / 다운로드 / 플레이 / 설정)
- `SteamSession`         : JavaSteam 로그인, Steam Guard(앱 코드·이메일·모바일 승인), 토큰 자동 로그인
- `GmodDownloadService`  : 포그라운드 서비스로 DepotDownloader 실행, 알림 진행률, 취소
- `GmodConfig`           : 설치 경로/상태, 엔진 prefs(gamepath, gamedir=garrysmod, argv) 동기화

## 바뀐 것
- Ant(build.xml) → Gradle(build.gradle). minSdk 26, ABI armeabi-v7a 고정
- 앱 이름 `Garry's mod(android)`, 홈 아이콘은 새 런처. 기존 srceng 런처는 "srceng 고급 설정" 버튼으로 진입
- `ValveActivity2` : gamedir 기본값 hl2 → prefs의 garrysmod
- 설치 위치 기본값: 앱 전용 폴더 (Android/data/<패키지>/files/GarrysMod). 앱 삭제 시 같이 삭제됨

## 주의
- 비밀번호는 저장하지 않고 Steam이 발급한 refresh token만 앱 내부 저장소에 보관
- 계정에 Garry's Mod가 구매되어 있어야 다운로드됨 (약 수 GB 여유 공간 필요)
- applicationId 를 `com.valvesoftware.source.gmod` 로 바꿨음. 네이티브가 패키지명을 하드코딩했다면 build.gradle 에서 되돌릴 것
- 실제 GMod 실행에는 srceng 쪽 네이티브(client/server)가 GMod의 루아/게임 코드를 지원해야 함. 런처는 파일 준비와 실행 연결까지만 담당
