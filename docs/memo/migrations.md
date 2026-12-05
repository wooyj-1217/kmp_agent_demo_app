# 저장 스키마와 마이그레이션 제안

서버 원본은 PostgreSQL이며 Exposed SQL DSL(JDBC)로 접근한다. Flyway의 V1__init.sql에 작업공간 리비전 카운터, 메모(id/title/body/revision/deleted/updated_at/conflict_of), opId·payload hash·result 멱등 영수증 테이블과 인덱스를 정의한다. 서버 시작 시 Flyway 검증·마이그레이션이 실패하면 준비 완료로 응답하지 않는다. Exposed SchemaUtils 자동 변경으로 Flyway 이력을 우회하지 않는다.

클라이언트는 SQLite·SQLDelight의 공통 .sq 스키마와 .sqm 마이그레이션을 사용한다. 메모 ID·본문·서버 리비전·로컬 버전·dirty·삭제 표식·충돌 참조와 전송 opId·전송 버전을 보존한다. 초기 생성과 실제 이전 스키마에서의 업그레이드를 구분해 검증한다. Android/iOS의 기존 데이터가 있는 DB를 삭제 후 재생성하여 마이그레이션 PASS로 처리하지 않는다.

웹은 같은 논리 SQL 스키마를 비동기 SQLDelight 드라이버로 사용한다. IndexedDB에 보관한 SQLite 이미지와 schema version을 읽어 마이그레이션하고, 성공한 새 이미지의 영속 저장이 끝난 뒤에만 저장 완료로 표시한다. 실패한 이미지를 정상 원본 위에 덮어쓰지 않는다. 같은 origin의 여러 탭 쓰기 충돌과 이미지 재로딩을 검증한다. 브라우저 저장소를 사용자가 삭제하거나 private session을 종료했을 때의 보존은 일반 재시작 보존과 구분한다.

검증에는 새 설치·한글/이모지/긴 본문·dirty 편집이 남은 업그레이드·실패 시 기존 데이터 유지·서버 재시작·브라우저 새로고침을 포함한다. 실패 시 기존 DB·로그를 보존하고 원본 백업에서 복구하는 절차를 마련한다. 적용 후 이전 바이너리로의 자동 다운그레이드는 보장하지 않으며, 재시도·복구를 위해 임의 destructive SQL을 실행하지 않는다. 격리 시험 데이터의 초기화만 시험 드라이버가 소유한다.
