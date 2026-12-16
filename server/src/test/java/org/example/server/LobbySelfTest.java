package org.example.server;

import hockey.common.protocol.Message.*;
import hockey.common.protocol.MessageCodec;
import hockey.common.protocol.Protocol;
import hockey.common.rules.MatchEngine.Phase;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static hockey.common.physics.PhysicsConstants.MALLET_RADIUS;

/** 실제 서버 프로세스와 TCP로 검사한다. main을 직접 실행하며 실패하면 AssertionError로 끝난다. */
public final class LobbySelfTest {
    public static void main(String[] args) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process server = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                HockeyServer.class.getName(), "0").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (BufferedReader log = server.inputReader();
             var reader = Executors.newSingleThreadExecutor()) {
            String firstLine = reader.submit(log::readLine).get(10, TimeUnit.SECONDS);
            check(firstLine != null, "서버 실행");
            int port = Integer.parseInt(firstLine.replaceAll("[^0-9]", ""));
            reader.submit(() -> {
                while (log.readLine() != null) { }
                return null;
            });
            try {
                registration(port);
                waitingRoom(port);
                kickFromWaitingRoom(port);
                mapSelection(port);
                normalGame(port);
                concurrentJoin(port);
                disconnectCleanup(port);
                invitations(port);
                reconnectGame(port);
                System.out.println("LobbySelfTest: 접속·방·내보내기·맵·경기·초대·재접속 모두 통과");
            } finally {
                server.destroy();
                if (!server.waitFor(5, TimeUnit.SECONDS)) {
                    server.destroyForcibly().waitFor();
                }
            }
        } finally {
            if (server.isAlive()) {
                server.destroyForcibly().waitFor();
            }
        }
    }

    private static void registration(int port) throws Exception {
        try (Peer idle = new Peer(port); Peer first = new Peer(port); Peer second = new Peer(port)) {
            idle.out.writeUTF("HELLO");
            idle.out.flush();
            first.send(new Hello("  Hockey  "));
            String token = first.next(Welcome.class).token();
            UUID.fromString(token);
            second.send(new CreateRoom(5, true));
            second.failure("CREATE_ROOM", RoomFailReason.NOT_REGISTERED);
            second.send(new Hello("hOcKeY"));
            check(second.next(HelloFailed.class).reason() == HelloFailReason.DUPLICATE_NICKNAME, "닉네임 중복");
            second.send(new Hello(" "));
            check(second.next(HelloFailed.class).reason() == HelloFailReason.INVALID_NICKNAME, "빈 이름");
            second.send(new Hello("bad name"));
            check(second.next(HelloFailed.class).reason() == HelloFailReason.INVALID_NICKNAME, "허용되지 않는 이름");
            second.send(new Hello("성진"));
            check(!token.equals(second.next(Welcome.class).token()), "토큰 분리");
            second.send(new Hello("다른이름"));
            check(second.next(HelloFailed.class).reason() == HelloFailReason.ALREADY_REGISTERED, "이중 등록");
        }
    }

    private static void waitingRoom(int port) throws Exception {
        try (Peer host = login(port, "방장"); Peer guest = login(port, "손님"); Peer observer = login(port, "관찰자")) {
            observer.send(new ListRooms());
            observer.next(RoomList.class);
            host.send(new Ready(true));
            host.failure("READY", RoomFailReason.NOT_IN_ROOM);
            host.send(new CreateRoom(4, true));
            host.failure("CREATE_ROOM", RoomFailReason.INVALID_SETTINGS);
            host.send(new CreateRoom(5, true));
            RoomUpdate room = host.next(RoomUpdate.class);
            String code = room.code();
            check(code.matches("[A-HJKMNP-Z2-9]{5}"), "혼동 문자 없는 5자 코드");
            check(room.members().equals(List.of(new RoomMember("방장", true, false))), "생성자는 방장");
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.playerCount() == 1));

            host.send(new CreateRoom(5, true));
            host.failure("CREATE_ROOM", RoomFailReason.ALREADY_IN_ROOM);
            host.send(new Start());
            host.failure("START", RoomFailReason.NOT_READY);
            host.send(new Ready(true));
            host.failure("READY", RoomFailReason.GUEST_ONLY);
            guest.send(new JoinRoom("XXXXX"));
            guest.joinFailureList(RoomFailReason.NOT_FOUND)
                    .rooms().stream().filter(r -> r.code().equals(code)).findFirst()
                    .orElseThrow(() -> new AssertionError("없는 코드로 입장 실패 후 공개 방 목록"));
            guest.send(new JoinRoom(" " + code.toLowerCase(Locale.ROOT) + " "));
            sameRoom(host, guest, r -> r.members().size() == 2);
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.playerCount() == 2));
            observer.send(new JoinRoom(code));
            check(observer.joinFailureList(RoomFailReason.FULL).rooms().stream()
                    .anyMatch(r -> r.code().equals(code) && r.playerCount() == 2), "만석 상태를 포함한 갱신 목록");
            guest.send(new JoinRoom(code));
            guest.failure("JOIN_ROOM", RoomFailReason.ALREADY_IN_ROOM);
            guest.send(new Settings(7, false));
            guest.failure("SETTINGS", RoomFailReason.HOST_ONLY);
            guest.send(new Start());
            guest.failure("START", RoomFailReason.HOST_ONLY);
            host.send(new Start());
            host.failure("START", RoomFailReason.NOT_READY);

            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            host.send(new Settings(5, true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            host.send(new Settings(-1, false));
            host.failure("SETTINGS", RoomFailReason.INVALID_SETTINGS);
            host.send(new Settings(7, false));
            sameRoom(host, guest, r -> r.targetScore() == 7 && !r.isPublic() && !r.members().get(1).ready());
            observer.listWith(list -> list.rooms().stream().noneMatch(r -> r.code().equals(code)));
            guest.send(new LeaveRoom());
            guest.next(RoomLeft.class);
            host.next(RoomUpdate.class);
            guest.send(new JoinRoom(code));
            sameRoom(host, guest, r -> !r.isPublic() && r.members().size() == 2);

            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            guest.send(new Ready(false));
            sameRoom(host, guest, r -> !r.members().get(1).ready());
            host.send(new Settings(7, true));
            sameRoom(host, guest, RoomUpdate::isPublic);
            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            host.send(new Start());
            sameRoom(host, guest, RoomUpdate::started);
            check(host.next(GameStart.class).equals(new GameStart(code, 0, 7)), "방장 진영");
            check(guest.next(GameStart.class).equals(new GameStart(code, 1, 7)), "게스트 진영");
            observer.listWith(list -> list.rooms().stream().noneMatch(r -> r.code().equals(code)));
            host.send(new Start());
            host.failure("START", RoomFailReason.STARTED);
            host.send(new Settings(5, true));
            host.failure("SETTINGS", RoomFailReason.STARTED);
            host.send(new Kick("손님"));
            host.failure(Protocol.KICK, RoomFailReason.STARTED);
            guest.send(new Ready(false));
            guest.failure("READY", RoomFailReason.STARTED);
            observer.send(new JoinRoom(code));
            check(observer.joinFailureList(RoomFailReason.STARTED).rooms().stream()
                    .noneMatch(r -> r.code().equals(code)), "경기 중인 방을 제외한 갱신 목록");

            check(host.next(State.class).ackSeq() == -1 && guest.next(State.class).ackSeq() == -1, "초기 입력 번호");
            host.send(new Input(5, 100, 900));
            guest.send(new Input(9, 500, 100));
            host.send(new Input(6, Double.NaN, 750));
            host.send(new Input(4, 500, 750));
            State a = host.stateWithAck(5);
            State b = guest.stateWithAck(9);
            check(a.snapshot().tick() > 0 && b.snapshot().tick() > 0, "틱 진행");
            host.send(new Input(7, 100, 900));
            check(host.stateWithAck(7).ackSeq() == 7, "유효 입력으로 보정");

            host.send(new LeaveRoom());
            host.failure("LEAVE_ROOM", RoomFailReason.STARTED);
            guest.send(new LeaveGame());
            GameOver over = new GameOver(0, 0, 0, GameOverReason.FORFEIT);
            check(host.next(GameOver.class).equals(over) && guest.next(GameOver.class).equals(over), "게스트 기권");
            sameRoom(host, guest, r -> !r.started() && !r.members().get(1).ready());
            observer.listWith(list -> list.rooms().stream()
                    .anyMatch(r -> r.code().equals(code) && r.playerCount() == 2));

            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            host.send(new Start());
            sameRoom(host, guest, RoomUpdate::started);
            host.next(GameStart.class);
            guest.next(GameStart.class);
            check(guest.next(State.class).ackSeq() == -1, "재대결 입력 번호 초기화");
            host.send(new Quit());
            check(guest.next(GameOver.class).equals(new GameOver(1, 0, 0, GameOverReason.FORFEIT)), "방장 연결 종료");

            RoomUpdate promoted = guest.next(RoomUpdate.class);
            check(!promoted.started() && promoted.members().equals(List.of(new RoomMember("손님", true, false))),
                    "방장 승계와 준비 초기화");
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.hostName().equals("손님")));
            guest.send(new LeaveRoom());
            guest.next(RoomLeft.class);
            observer.listWith(list -> list.rooms().stream().noneMatch(r -> r.code().equals(code)));
            observer.send(new JoinRoom(code));
            check(observer.joinFailureList(RoomFailReason.NOT_FOUND).rooms().stream()
                    .noneMatch(r -> r.code().equals(code)), "삭제된 방을 제외한 갱신 목록");
            observer.send(new LeaveRoom());
            observer.failure("LEAVE_ROOM", RoomFailReason.NOT_IN_ROOM);
        }
    }

    private static void kickFromWaitingRoom(int port) throws Exception {
        try (Peer host = login(port, "내보내기방장"); Peer guest = login(port, "KickGuest");
             Peer observer = login(port, "로비관찰자")) {
            observer.send(new ListRooms());
            observer.next(RoomList.class);
            observer.send(new Kick("KickGuest"));
            observer.failure(Protocol.KICK, RoomFailReason.NOT_IN_ROOM);
            host.send(new CreateRoom(7, true, "FORTRESS"));
            String code = host.next(RoomUpdate.class).code();
            guest.send(new JoinRoom(code));
            sameRoom(host, guest, r -> r.members().size() == 2);
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.playerCount() == 2));
            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());

            guest.send(new Kick("내보내기방장"));
            guest.failure(Protocol.KICK, RoomFailReason.HOST_ONLY);
            host.send(new Kick("내보내기방장"));
            host.failure(Protocol.KICK, RoomFailReason.NO_SUCH_USER);
            host.send(new Kick("로비관찰자"));
            host.failure(Protocol.KICK, RoomFailReason.NO_SUCH_USER);
            host.send(new Kick("없는사람"));
            host.failure(Protocol.KICK, RoomFailReason.NO_SUCH_USER);

            host.send(new Kick(" kickguest "));
            guest.next(RoomLeft.class);
            RoomUpdate updated = host.next(RoomUpdate.class);
            check(updated.equals(new RoomUpdate(code, 7, true, "FORTRESS", false,
                    List.of(new RoomMember("내보내기방장", true, false)))), "방장·방 설정 유지 및 게스트 자리 비움");
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.playerCount() == 1));
            observer.usersWith(names -> names.containsAll(List.of("KickGuest", "로비관찰자")));

            host.send(new Kick("KickGuest"));
            host.failure(Protocol.KICK, RoomFailReason.NO_SUCH_USER);
            host.send(new Start());
            host.failure(Protocol.START, RoomFailReason.NOT_READY);
            guest.send(new JoinRoom(code));
            sameRoom(host, guest, r -> r.code().equals(code) && r.members().size() == 2 && !r.members().get(1).ready());
        }
    }

    private static void mapSelection(int port) throws Exception {
        try (var heartbeats = Executors.newScheduledThreadPool(2);
             Peer host = login(port, "맵방장"); Peer guest = login(port, "맵손님");
             Peer observer = login(port, "맵관찰자")) {
            observer.send(new ListRooms());
            observer.next(RoomList.class);
            host.send(new CreateRoom(5, true, "UNKNOWN"));
            host.failure(Protocol.CREATE_ROOM, RoomFailReason.INVALID_SETTINGS);
            host.send(new CreateRoom(5, true, "BUMPER"));
            RoomUpdate room = host.next(RoomUpdate.class);
            String code = room.code();
            check(room.map().equals("BUMPER"), "방 생성 시 맵 저장");
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.map().equals("BUMPER")));
            guest.send(new JoinRoom(code));
            sameRoom(host, guest, r -> r.map().equals("BUMPER") && r.members().size() == 2);
            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());

            guest.send(new Settings(5, true, "FORTRESS"));
            guest.failure(Protocol.SETTINGS, RoomFailReason.HOST_ONLY);
            host.send(new Settings(5, true, "UNKNOWN"));
            host.failure(Protocol.SETTINGS, RoomFailReason.INVALID_SETTINGS);
            host.send(new Settings(5, true, "BUMPER"));
            sameRoom(host, guest, r -> r.map().equals("BUMPER") && r.members().get(1).ready());
            host.send(new Settings(5, true, "FORTRESS"));
            sameRoom(host, guest, r -> r.map().equals("FORTRESS") && !r.members().get(1).ready());
            observer.listWith(list -> list.rooms().stream().anyMatch(r -> r.code().equals(code) && r.map().equals("FORTRESS")));
            host.send(new Start());
            host.failure(Protocol.START, RoomFailReason.NOT_READY);

            host.heartbeat(heartbeats);
            ScheduledFuture<?> guestPing = guest.heartbeat(heartbeats);
            startOnMap(host, guest, code, "FORTRESS");
            State corner = moveMallet(host, 0, 710, 1130);
            check(Math.abs(corner.snapshot().mallet0X() - 710) < 1 && Math.abs(corner.snapshot().mallet0Y() - 1130) < 1,
                    "넓은 맵의 가로·세로 입력 범위 적용");
            host.send(new Settings(5, true, "BUMPER"));
            host.failure(Protocol.SETTINGS, RoomFailReason.STARTED);
            guest.send(new LeaveGame());
            host.next(GameOver.class);
            guest.next(GameOver.class);
            sameRoom(host, guest, r -> r.map().equals("FORTRESS") && !r.started());

            host.send(new Settings(5, true, "BUMPER"));
            sameRoom(host, guest, r -> r.map().equals("BUMPER"));
            startOnMap(host, guest, code, "BUMPER");
            State blocked = moveMallet(host, 0, 580, 780);
            double distance = Math.hypot(blocked.snapshot().mallet0X() - 580, blocked.snapshot().mallet0Y() - 780);
            check(distance >= 30 + MALLET_RADIUS - 1e-6 && distance < 30 + MALLET_RADIUS + 2,
                    "서버가 원형 범퍼 바깥으로 말렛을 밀어냄");

            guestPing.cancel(false);
            guest.close();
            check(host.next(MatchStatus.class).seconds() == MatchStatus.WAITING, "맵 경기 중 끊김 감지");
            State frozen = host.next(State.class);
            try (Peer replacement = new Peer(port)) {
                replacement.send(new Reconnect(guest.token));
                check(replacement.next(Welcome.class).token().equals(guest.token), "같은 게스트로 재접속");
                check(replacement.next(RoomUpdate.class).map().equals("BUMPER"), "재접속 대기실 맵");
                check(replacement.next(GameStart.class).equals(new GameStart(code, 1, 5, "BUMPER")), "재접속 경기 맵");
                check(replacement.next(State.class).snapshot().equals(frozen.snapshot()), "재접속 시 기존 맵 경기의 틱과 좌표 보존");
                replacement.send(new LeaveGame());
                host.next(GameOver.class);
                replacement.next(GameOver.class);
                sameRoom(host, replacement, r -> r.map().equals("BUMPER") && !r.started());
            }
        }
    }

    private static void startOnMap(Peer host, Peer guest, String code, String map) throws IOException {
        guest.send(new Ready(true));
        sameRoom(host, guest, r -> r.members().get(1).ready());
        host.send(new Start());
        sameRoom(host, guest, r -> r.started() && r.map().equals(map));
        check(host.next(GameStart.class).equals(new GameStart(code, 0, 5, map)), "방장의 경기 맵 " + map);
        check(guest.next(GameStart.class).equals(new GameStart(code, 1, 5, map)), "게스트의 경기 맵 " + map);
    }

    private static State moveMallet(Peer host, int seq, double x, double y) throws IOException {
        host.send(new Input(seq, x, y));
        State state = host.stateWithAck(seq);
        for (int i = 0; i < 30; i++) {
            state = host.next(State.class);
        }
        return state;
    }

    private static void normalGame(int port) throws Exception {
        try (Peer host = login(port, "득점방장"); Peer guest = login(port, "득점손님")) {
            host.send(new CreateRoom(3, false));
            guest.send(new JoinRoom(host.next(RoomUpdate.class).code()));
            sameRoom(host, guest, r -> r.members().size() == 2);
            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            host.send(new Start());
            sameRoom(host, guest, RoomUpdate::started);
            host.next(GameStart.class);
            guest.next(GameStart.class);

            // 서브 쪽은 정면으로 슛하고, 상대 말렛은 골대 중앙에서 비켜 준다.
            for (int seq = 0; seq < 1_500; seq++) {
                State first = host.next(State.class);
                State second = guest.next(State.class);
                var state = first.snapshot();
                check(state.equals(second.snapshot()), "동일한 틱의 물리 상태와 점수");
                if (state.phase() == Phase.FINISHED) {
                    GameOver result = host.next(GameOver.class);
                    check(result.equals(guest.next(GameOver.class)), "양쪽 경기 결과 일치");
                    check(result.reason() == GameOverReason.NORMAL && state.score(result.winner()) == 3,
                            "목표 점수 도달로 정상 종료");
                    check(result.score0() == state.score0() && result.score1() == state.score1(), "최종 점수 일치");
                    sameRoom(host, guest, r -> !r.started() && !r.members().get(1).ready());
                    return;
                }
                shoot(host, guest, first, seq);
            }
            throw new AssertionError("목표 점수까지 경기를 완료하지 못했습니다.");
        }
    }

    private static void shoot(Peer host, Peer guest, State first, int seq) throws IOException {
        var state = first.snapshot();
        boolean playing = state.phase() == Phase.PLAYING;
        host.send(new Input(seq, state.server() == 0 ? 300 : 40,
                state.server() == 0 && playing ? 510 : 900));
        guest.send(new Input(seq, state.server() == 1 ? 300 : 40,
                state.server() == 1 && playing ? 490 : 100));
    }

    private static void concurrentJoin(int port) throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            for (int attempt = 0; attempt < 10; attempt++) {
                try (Peer host = login(port, "raceHost" + attempt);
                     Peer left = login(port, "raceA" + attempt);
                     Peer right = login(port, "raceB" + attempt)) {
                    host.send(new CreateRoom(3, true));
                    String code = host.next(RoomUpdate.class).code();
                    CyclicBarrier barrier = new CyclicBarrier(2);
                    var first = workers.submit(() -> {
                        barrier.await();
                        left.send(new JoinRoom(code));
                        return left.readWithoutUsers();
                    });
                    var second = workers.submit(() -> {
                        barrier.await();
                        right.send(new JoinRoom(code));
                        return right.readWithoutUsers();
                    });
                    List<Reply> replies = List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
                    check(replies.stream().filter(r -> r instanceof RoomUpdate).count() == 1, "마지막 자리 한 명 성공");
                    check(replies.stream().filter(r -> r.equals(new RoomFailed("JOIN_ROOM", RoomFailReason.FULL))).count() == 1,
                            "동시 입장 한 명 거절");
                    check(host.next(RoomUpdate.class).members().size() == 2, "정원 2명");
                }
            }
        }
    }

    private static void disconnectCleanup(int port) throws Exception {
        try (Peer host = login(port, "끊김방장"); Peer guest = login(port, "끊김손님");
             Peer other = login(port, "다른방장")) {
            host.send(new CreateRoom(5, true));
            String code = host.next(RoomUpdate.class).code();
            other.send(new CreateRoom(10, false));
            String otherCode = other.next(RoomUpdate.class).code();
            check(!code.equals(otherCode), "방 코드 분리");
            guest.send(new JoinRoom(code));
            sameRoom(host, guest, r -> r.code().equals(code));
            guest.socket.close();
            check(host.next(RoomUpdate.class).members().size() == 1, "EOF 게스트 퇴장");
            host.send(new Quit());
            host.expectClosed();
            other.send(new Settings(3, false));
            RoomUpdate ownRoom = other.next(RoomUpdate.class);
            check(ownRoom.code().equals(otherCode) && ownRoom.members().size() == 1, "다른 방 상태 유지");
        }
        try (Peer host = login(port, "승계방장"); Peer guest = login(port, "승계손님")) {
            host.send(new CreateRoom(5, true));
            guest.send(new JoinRoom(host.next(RoomUpdate.class).code()));
            sameRoom(host, guest, r -> r.members().size() == 2);
            host.socket.close();
            check(guest.next(RoomUpdate.class).members().equals(List.of(new RoomMember("승계손님", true, false))),
                    "EOF 방장 승계");
        }
    }

    private static void invitations(int port) throws Exception {
        try (Peer host = login(port, "초대방장"); Peer guest = login(port, "초대손님");
             Peer second = login(port, "두번째"); Peer other = login(port, "경쟁방장")) {
            host.usersWith(names -> names.containsAll(List.of("초대방장", "초대손님", "두번째", "경쟁방장")));
            host.send(new Invite("없는사람"));
            host.failure("INVITE", RoomFailReason.NO_SUCH_USER);
            host.send(new Invite("초대방장"));
            host.failure("INVITE", RoomFailReason.USER_BUSY);

            host.send(new Invite("초대손님"));
            RoomUpdate room = host.next(RoomUpdate.class);
            check(!room.isPublic() && room.targetScore() == 5 && room.map().equals("CLASSIC"),
                    "로비 초대는 5점 기본 맵 비공개 방 생성");
            check(guest.next(Invited.class).equals(new Invited("초대방장", 15)), "초대 팝업 필드");
            guest.usersWith(names -> !names.contains("초대방장") && names.contains("초대손님"));
            other.send(new Invite("초대손님"));
            other.failure("INVITE", RoomFailReason.USER_BUSY);
            guest.send(new InviteReply("경쟁방장", true));
            guest.failure("INVITE_REPLY", RoomFailReason.NO_SUCH_INVITE);
            guest.send(new InviteReply("초대방장", false));
            check(host.next(InviteResult.class).equals(new InviteResult("초대손님", InviteOutcome.DECLINED)),
                    "거절 응답");
            host.send(new Invite("초대손님"));
            host.failure("INVITE", RoomFailReason.USER_BUSY);

            host.send(new Invite("두번째"));
            second.next(Invited.class);
            second.socket.setSoTimeout(20_000);
            // 두 번째 요청에 응답하지 않아도 서버 타이머가 끝낸다.
            check(second.next(InviteCancelled.class).equals(new InviteCancelled("초대방장")), "15초 만료 팝업 종료");
            check(host.next(InviteResult.class).equals(new InviteResult("두번째", InviteOutcome.EXPIRED)), "만료 결과");
            second.send(new InviteReply("초대방장", true));
            second.failure("INVITE_REPLY", RoomFailReason.NO_SUCH_INVITE);

            host.send(new Invite("초대손님"));
            guest.next(Invited.class);
            host.send(new Invite("두번째"));
            second.next(Invited.class);
            guest.send(new InviteReply("초대방장", true));
            sameRoom(host, guest, r -> r.code().equals(room.code()) && r.members().size() == 2);
            check(host.next(InviteResult.class).equals(new InviteResult("초대손님", InviteOutcome.ACCEPTED)),
                    "10초 경과 후 재초대와 수락");
            second.next(InviteCancelled.class);
            host.failure("INVITE", RoomFailReason.NO_SUCH_INVITE);
            host.usersWith(names -> !names.contains("초대손님") && names.contains("두번째"));
            guest.send(new Invite("두번째"));
            guest.failure("INVITE", RoomFailReason.HOST_ONLY);
            host.send(new Invite("두번째"));
            host.failure("INVITE", RoomFailReason.FULL);
            guest.send(new LeaveRoom());
            guest.next(RoomLeft.class);
            host.next(RoomUpdate.class);
            second.usersWith(names -> names.contains("초대손님"));
            host.send(new Invite("두번째"));
            second.next(Invited.class);
            host.send(new Quit());
            check(second.next(InviteCancelled.class).equals(new InviteCancelled("초대방장")), "방장 연결 종료로 취소");
            second.send(new InviteReply("초대방장", true));
            second.failure("INVITE_REPLY", RoomFailReason.NO_SUCH_INVITE);
        }
    }

    private static void reconnectGame(int port) throws Exception {
        try (var heartbeats = Executors.newScheduledThreadPool(2);
             Peer host = login(port, "복구방장"); Peer guest = login(port, "복구손님")) {
            host.send(new CreateRoom(3, false));
            String code = host.next(RoomUpdate.class).code();
            guest.send(new JoinRoom(code));
            sameRoom(host, guest, r -> r.members().size() == 2);
            guest.send(new Ready(true));
            sameRoom(host, guest, r -> r.members().get(1).ready());
            host.send(new Start());
            sameRoom(host, guest, RoomUpdate::started);
            host.next(GameStart.class);
            guest.next(GameStart.class);

            for (int seq = 0; ; seq++) {
                check(seq < 600, "재접속 시험 전 득점");
                State first = host.next(State.class);
                guest.next(State.class);
                if (first.snapshot().phase() == Phase.GOAL) {
                    break;
                }
                shoot(host, guest, first, seq);
            }
            ScheduledFuture<?> hostPing = host.heartbeat(heartbeats);
            guest.socket.setSoTimeout(7000);
            long silentAt = System.nanoTime();
            check(guest.next(MatchStatus.class).seconds() == MatchStatus.WAITING, "무응답 일시정지");
            State frozen = guest.next(State.class);
            check(frozen.snapshot().equals(guest.next(State.class).snapshot()), "일시정지 중 경기 틱과 점수 유지");
            try {
                while (System.nanoTime() - silentAt < TimeUnit.SECONDS.toNanos(7)) {
                    guest.read();
                }
                throw new AssertionError("무응답 소켓이 닫히지 않았습니다.");
            } catch (EOFException expected) {
                check(System.nanoTime() - silentAt >= TimeUnit.MILLISECONDS.toNanos(4600), "5초 가까이 소켓 유지");
            }
            check(host.next(MatchStatus.class).seconds() == MatchStatus.WAITING, "상대에게도 일시정지 알림");

            try (Peer replacement = new Peer(port); Peer other = new Peer(port)) {
                other.send(new Reconnect(host.token));
                check(other.next(ReconnectFailed.class).retryable(), "응답 중인 소켓 교체 거절");
                replacement.send(new Reconnect(guest.token));
                check(replacement.next(Welcome.class).token().equals(guest.token), "기존 토큰으로 새 소켓 인증");
                check(replacement.next(RoomUpdate.class).code().equals(code), "기존 방 유지");
                check(replacement.next(GameStart.class).equals(new GameStart(code, 1, 3)), "게스트 진영 유지");
                check(replacement.next(MatchStatus.class).seconds() == 3, "재개 카운트다운 시작");
                State restored = replacement.next(State.class);
                check(restored.snapshot().equals(frozen.snapshot()) && restored.ackSeq() == -1,
                        "경기 상태 보존, 새 연결 입력 번호 초기화");
                ScheduledFuture<?> guestPing = replacement.heartbeat(heartbeats);
                for (int seconds = 2; seconds >= 0; seconds--) {
                    check(replacement.next(MatchStatus.class).seconds() == seconds, "재개 카운트다운 " + seconds);
                }
                replacement.send(new Input(0, 300, 180));
                check(replacement.stateWithAck(0).snapshot().tick() > frozen.snapshot().tick(), "새 입력으로 같은 경기 진행");

                guestPing.cancel(false);
                long disconnectedAt = System.nanoTime();
                replacement.close();
                GameOver over = host.awaitGameOver(TimeUnit.SECONDS.toNanos(35));
                check(over.reason() == GameOverReason.FORFEIT && over.winner() == 0, "유예 만료로 상대 기권승");
                check(System.nanoTime() - disconnectedAt >= TimeUnit.SECONDS.toNanos(30), "30초 동안 경기 자리 유지");
                check(host.next(RoomUpdate.class).members().size() == 1, "유예 만료 뒤 방 정리");
                other.send(new Reconnect(guest.token));
                check(!other.next(ReconnectFailed.class).retryable(), "만료된 재접속 토큰 거절");
            } finally {
                hostPing.cancel(false);
            }
        }
    }

    private static Peer login(int port, String nickname) throws IOException {
        Peer peer = new Peer(port);
        peer.send(new Hello(nickname));
        peer.token = peer.next(Welcome.class).token();
        return peer;
    }

    private static void sameRoom(Peer host, Peer guest, Predicate<RoomUpdate> condition) throws IOException {
        RoomUpdate first = host.next(RoomUpdate.class);
        RoomUpdate second = guest.next(RoomUpdate.class);
        check(first.equals(second) && condition.test(first), "양쪽의 같은 방 상태 " + first);
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
    }

    private static final class Peer implements AutoCloseable {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;
        String token;

        Peer(int port) throws IOException {
            socket = new Socket("127.0.0.1", port);
            socket.setSoTimeout(5000);
            in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());
        }

        synchronized void send(Request request) throws IOException {
            MessageCodec.writeRequest(out, request);
        }

        ScheduledFuture<?> heartbeat(ScheduledExecutorService heartbeats) {
            return heartbeats.scheduleAtFixedRate(() -> {
                try {
                    send(new Ping());
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, 0, Protocol.HEARTBEAT_MS, TimeUnit.MILLISECONDS);
        }

        Reply read() throws IOException {
            return MessageCodec.readReply(in);
        }

        Reply readWithoutUsers() throws IOException {
            Reply reply;
            do {
                reply = read();
            } while (reply instanceof UserList);
            return reply;
        }

        void expectClosed() throws IOException {
            try {
                throw new AssertionError("연결이 닫히기 전에 받은 메시지: " + readWithoutUsers());
            } catch (EOFException expected) {
                // 대기 중이던 접속자 목록을 제외하면 연결은 닫혀야 한다.
            }
        }

        void usersWith(Predicate<List<String>> condition) throws IOException {
            while (!condition.test(next(UserList.class).names())) {
                // 이전 목록 알림부터 순서대로 소비한다.
            }
        }

        <T extends Reply> T next(Class<T> type) throws IOException {
            Reply reply = read();
            while ((reply instanceof RoomList && type != RoomList.class)
                    || (reply instanceof UserList && type != UserList.class)
                    || (reply instanceof Pong && type != Pong.class)
                    || (reply instanceof MatchStatus && type != MatchStatus.class)
                    || (reply instanceof State && type != State.class)) {
                reply = read();
            }
            check(type.isInstance(reply), "예상 " + type.getSimpleName() + ", 수신 " + reply);
            return type.cast(reply);
        }

        State stateWithAck(int expected) throws IOException {
            for (int i = 0; i < 60; i++) {
                State state = next(State.class);
                check(state.ackSeq() <= expected, "잘못된 입력 번호 " + state.ackSeq());
                if (state.ackSeq() == expected) {
                    return state;
                }
            }
            throw new AssertionError("입력 응답이 오지 않았습니다: " + expected);
        }

        GameOver awaitGameOver(long timeoutNanos) throws IOException {
            long deadline = System.nanoTime() + timeoutNanos;
            while (System.nanoTime() - deadline < 0) {
                if (read() instanceof GameOver result) {
                    return result;
                }
            }
            throw new AssertionError("제한 시간 내 경기 종료 결과가 없습니다.");
        }

        void failure(String command, RoomFailReason reason) throws IOException {
            check(next(RoomFailed.class).equals(new RoomFailed(command, reason)), command + " 실패 사유 " + reason);
        }

        RoomList joinFailureList(RoomFailReason reason) throws IOException {
            failure("JOIN_ROOM", reason);
            Reply reply = read();
            check(reply instanceof RoomList, "입장 실패 직후 목록 갱신: " + reply);
            return (RoomList) reply;
        }

        void listWith(Predicate<RoomList> condition) throws IOException {
            RoomList list;
            do {
                list = next(RoomList.class);
            } while (!condition.test(list));
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
