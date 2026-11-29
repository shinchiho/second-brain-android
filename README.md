# 세컨드브레인 (Second Brain Android)

카카오톡 '나와의 채팅'을 대체하는 AI 제2의 두뇌 안드로이드 네이티브 앱 + Supabase 백엔드 풀세트입니다.

## 포함된 구성
1. `supabase/`
   - `migrations/20261129_init.sql`: `pgvector(768)` + `profiles` + `memos` + `tags` + `match_memos` RPC + RLS
   - `functions/ingest-memo`: 월 30건 무료 한도 체크, 중복 URL 병합, OpenGraph fallback, Gemini 구조화 분류/OCR, 임베딩 생성
   - `functions/ingest-batch`: 카톡 `.txt` 20건 배치 분류
   - `functions/search-rag`: `pgvector` 의미 기반 RAG 검색
2. `android/`
   - Kotlin + Jetpack Compose + Material 3
   - `ShareReceiverActivity`: 투명 오버레이 1초 무전환 공유 수신 + `Sharing Shortcuts API`
   - `ShareUploadWorker`: 2분 연속 공유 병합 업로드
   - `KakaoTxtParser`: 안드로이드/PC 카카오톡 내보내기 `.txt` 파서
   - `BillingManager`: Google Play Billing v7 월/연 구독
3. `.github/workflows/android-build.yml`
   - `main` 브랜치 푸시 시 GitHub Actions에서 자동으로 `assembleDebug` APK 빌드 및 Artifact 생성
4. `docs/privacy.html`
   - Google Play 스토어 제출용 개인정보처리방침

## 출시 전 3단계 세팅
1. **Supabase**: `supabase db push` 후 `GEMINI_API_KEY` 시크릿 등록 및 3개 Edge Functions 배포
2. **Android 설정**: `android/app/build.gradle.kts`의 `SUPABASE_URL`, `SUPABASE_ANON_KEY` 입력 후 푸시 → GitHub Actions에서 APK 다운로드
3. **Google Play Console**: 개인 개발자 등록($25·본인인증) 후 서명된 `.aab` 업로드 및 `second_brain_pro_monthly` / `second_brain_pro_yearly` 정기결제 상품 연결
