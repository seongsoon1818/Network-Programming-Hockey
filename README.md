# 2인용 네트워크 에어하키

두 사람이 각자 다른 PC에서 서버에 접속해 실시간으로 대결하는 에어하키 게임입니다. 네트워크프로그래밍 5조 프로젝트입니다.

- 마우스로 말렛을 움직여 퍽을 치고, 상대 골대에 넣으면 득점합니다.
- 퍽·충돌·골은 **서버만** 판정합니다. 클라이언트는 같은 물리 코드로 서버 상태가 오기 전까지를 미리 계산(예측)하고, 서버 상태가 오면 맞춥니다(보정).
- Java 21, Swing, TCP 소켓만 씁니다. 외부 라이브러리는 없습니다.

## 폴더 구성

| 폴더 | 내용 |
|---|---|
| `common/` | 서버와 클라이언트가 함께 쓰는 코드: 물리(`physics`), 경기 규칙(`rules`), 메시지 형식(`protocol`) |
| `server/` | 로비·방·초대 처리와 방마다 60Hz 경기 루프 |
| `client/` | Swing 화면(접속·로비·대기실·경기), 예측·보정, 연습 모드 |

## 빌드

JDK 21과 Maven이 필요합니다. 저장소 맨 위 폴더에서:

```bash
mvn package
```

실행 jar 두 개가 만들어집니다.

- `server/target/hockey-server.jar`
- `client/target/hockey-client.jar`

## 실행

서버(기본 포트 5000):

```bash
java -jar server/target/hockey-server.jar
```

다른 포트로 띄우려면 포트 번호를 붙입니다. macOS는 5000번을 AirPlay 수신이 쓰고 있을 수 있어서, 그때는 다른 포트를 씁니다.

```bash
java -jar server/target/hockey-server.jar 5050
```

클라이언트:

```bash
java -jar client/target/hockey-client.jar
```

접속 화면에 서버 주소·포트·닉네임을 넣고 접속합니다. 한 PC에서 시험하려면 클라이언트를 두 개 띄우면 됩니다.

- 터미널에서 클라이언트를 실행하면, 온라인 경기에서 나갈 때 `[경기 측정]` 줄로 평균·최대 지연과 보정 크기가 찍힙니다.

## 기능

- **접속**: 닉네임으로 접속합니다(대소문자 무시 중복 검사).
- **방**: 방을 만들고(목표 점수, 맵, 공개 여부) 방 코드나 공개 방 목록으로 들어갑니다. 게스트가 준비하면 방장이 시작합니다.
- **경기**: 먼저 목표 점수에 닿으면 이깁니다. 2P는 화면이 뒤집혀 누구나 자기 말렛이 아래에 보입니다. 경기가 끝나면 대기실로 돌아갑니다.
- **연습 모드**: 서버 없이 컴퓨터 상대와 합니다. 접속 화면과 로비에서 맵을 골라 시작합니다.

### 맵

| 맵 | 내용 |
|---|---|
| 기본 | 장애물 없는 600×1000 경기장 |
| 범퍼 | 760×1200 경기장. 가운데와 양 진영의 범퍼가 퍽을 세게 튕겨 냅니다. |
| 요새 | 760×1200 경기장. 골대 앞을 비스듬한 벽이 막아, 벽 옆 틈을 노리거나 옆벽에 맞혀 꺾어 넣어야 합니다. |

모든 맵은 가운데를 중심으로 180도 돌려도 같은 모양이라 두 사람에게 공평합니다.

## 테스트

JUnit 없이 각 테스트 클래스의 `main`을 실행하는 방식입니다. 실패하면 예외로 끝납니다. `mvn test-compile` 뒤 맨 위 폴더에서:

```bash
CP="common/target/classes:common/target/test-classes:client/target/classes:client/target/test-classes:server/target/classes:server/target/test-classes"
for t in hockey.common.protocol.MessageCodecSelfTest hockey.common.rules.MatchEngineSelfTest \
         hockey.common.physics.PhysicsSelfTest hockey.common.physics.GameMapSelfTest \
         hockey.client.net.UnknownCommandSelfTest hockey.client.game.NetworkMatchSelfTest \
         hockey.client.game.OnlineGameSocketSelfTest hockey.client.game.PracticeMatchSelfTest \
         hockey.client.game.PredictorSelfTest hockey.client.dev.HandshakeSmokeTest \
         org.example.server.LobbySelfTest; do
  java -cp "$CP" "$t"
done
```

## 에셋

그림·소리 파일을 쓰지 않습니다. 경기장, 말렛, 퍽, 장애물은 모두 Java2D 도형으로 코드에서 그립니다.
