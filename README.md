# 기차 나우 (TrainInfo)

LiveFeed(Company G) · 실시간 생활정보 — **역 선택 → 열차 도착·운행정보**(KTX·ITX·무궁화).
다크 테마, Kotlin + Jetpack Compose (Material3).

- applicationId: `io.github.papaya5rhw1984.traininfo`
- minSdk 24 / targetSdk 34
- 권한: **INTERNET 만** (위치/GPS·개인정보 수집 없음, 역은 사용자가 직접 선택)

## 데이터 소스 (data.go.kr 무료 공공키)

국토교통부 **열차운행정보** API
(`apis.data.go.kr/1613000/TrainInfoService`).
- 응답 `response.body.items.item` 의 **단일(JSONObject)/복수(JSONArray)** 를 모두 방어 파싱.
- **throttle**: 같은 역 60초 내 최대 2회 호출(역 변경·칩 선택은 force 로 우회).
- **캐시**: 역별 마지막 성공 응답을 세션 메모리에 보관 → 오프라인/실패 시 폴백 표시.

## API 키 발급 → 주입 (소스 하드코딩 0)

1. https://www.data.go.kr 에서 "열차운행정보" 활용신청 → **일반 인증키(Decoding)** 발급.
2. 프로젝트 루트 `local.properties` 에 한 줄 추가:

   ```
   TRAIN_API_KEY=발급받은_서비스키
   ```

3. 다시 빌드하면 `BuildConfig.TRAIN_API_KEY` 로 주입됩니다.

> ⚠️ 키가 없으면 (`sample`) **예시 데이터**로 화면이 구성되어 빌드/실행은 항상 됩니다.
> 실시간 데이터는 키 주입 후 표시됩니다.

## 빌드

```
./gradlew assembleDebug
```

런처 아이콘은 출시 단계에서 별도 교체(현재 기본 아이콘).
