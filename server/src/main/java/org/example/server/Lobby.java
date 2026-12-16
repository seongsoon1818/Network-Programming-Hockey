package org.example.server;

import hockey.common.physics.GameMap;
import hockey.common.protocol.Message.*;
import hockey.common.protocol.Nicknames;
import hockey.common.protocol.Protocol;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

final class Lobby implements Runnable {
    private static final String CODE_CHARACTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final int INVITE_SECONDS = 15;
    private static final long INVITE_NANOS = TimeUnit.SECONDS.toNanos(INVITE_SECONDS);
    private static final long DECLINE_COOLDOWN_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long TIMER_CHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final long PAUSE_AFTER_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
    private static final long DROP_AFTER_NANOS = TimeUnit.MILLISECONDS.toNanos(Protocol.SILENT_DROP_MS);
    private static final long RECONNECT_GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(Protocol.RECONNECT_GRACE_MS);
    private static final int INVITE_ROOM_SCORE = 5;

    private record PendingInvite(PlayerSession sender, PlayerSession recipient, Room room, long expiresAt) {}
    private record InvitePair(String sender, String recipient) {
        InvitePair(PlayerSession sender, PlayerSession recipient) {
            this(Nicknames.key(sender.nickname), Nicknames.key(recipient.nickname));
        }
    }

    private final SecureRandom random = new SecureRandom();
    private final BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    // 등록, 방 입장, 준비, 종료는 모두 이 로비 스레드에서 순서대로 처리한다.
    private final Map<ClientConnection, PlayerSession> players = new HashMap<>();
    private final Map<String, PlayerSession> playersByName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, PlayerSession> playersByToken = new HashMap<>();
    private final Map<String, Room> rooms = new LinkedHashMap<>();
    private final Map<PlayerSession, PendingInvite> invitations = new HashMap<>();
    private final Map<InvitePair, Long> declineCooldowns = new HashMap<>();

    void post(ClientConnection client, Request request) {
        events.add(() -> handle(client, request));
    }

    void postDisconnect(ClientConnection client, boolean intentional) {
        events.add(() -> disconnect(client, intentional));
    }

    @Override
    public void run() {
        long nextExpiryCheck = System.nanoTime();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                long now = System.nanoTime();
                if (now - nextExpiryCheck >= 0) {
                    expireInvitations(now);
                    checkGameConnections(now);
                    nextExpiryCheck = now + TIMER_CHECK_NANOS;
                }
                // 새 요청이 없어도 서버가 초대 만료를 처리한다.
                Runnable event = events.poll(nextExpiryCheck - now, TimeUnit.NANOSECONDS);
                if (event != null) {
                    event.run();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void handle(ClientConnection client, Request request) {
        if (request instanceof Hello hello) {
            register(client, hello.nickname());
            return;
        }
        if (request instanceof Reconnect reconnect) {
            reconnect(client, reconnect.token());
            return;
        }
        // INPUT은 GAME_OVER를 받기 직전까지 올 수 있다.
        PlayerSession player = players.get(client);
        if (player != null) {
            player.lastSeen = System.nanoTime();
        }
        if (request instanceof Input input) {
            if (player != null && player.room != null && player.room.started()) {
                player.room.game.input(player.room.host == player ? 0 : 1, player.epoch, input);
            }
            return;
        }
        if (player == null) {
            fail(client, commandOf(request), RoomFailReason.NOT_REGISTERED);
            return;
        }
        switch (request) {
            case CreateRoom m -> createRoom(player, m);
            case JoinRoom m -> joinRoom(player, m.code());
            case Ping m -> client.send(new Pong());
            case ListRooms m -> {
                player.watchingRooms = true;
                client.send(roomList());
            }
            case Ready m -> setReady(player, m.ready());
            case Settings m -> changeSettings(player, m);
            case Start m -> startGame(player);
            case LeaveGame m -> {
                Room room = player.room;
                if (room != null && room.started()) {
                    room.game.forfeit(room.host == player ? 0 : 1);
                }
            }
            case LeaveRoom m -> {
                if (requireWaitingRoom(player, Protocol.LEAVE_ROOM) != null) {
                    leaveRoom(player);
                    client.send(new RoomLeft());
                    publishMembership();
                }
            }
            case Kick m -> kick(player, m.name());
            case Invite m -> invite(player, m.name());
            case InviteReply m -> replyToInvite(player, m);
            default -> throw new IllegalArgumentException("로비에서 처리할 수 없는 요청입니다.");
        }
    }

    private static String commandOf(Request request) {
        return switch (request) {
            case Hello m -> Protocol.HELLO;
            case Quit m -> Protocol.QUIT;
            case Ping m -> Protocol.PING;
            case Reconnect m -> Protocol.RECONNECT;
            case CreateRoom m -> Protocol.CREATE_ROOM;
            case JoinRoom m -> Protocol.JOIN_ROOM;
            case ListRooms m -> Protocol.LIST_ROOMS;
            case Ready m -> Protocol.READY;
            case Settings m -> Protocol.SETTINGS;
            case Start m -> Protocol.START;
            case LeaveRoom m -> Protocol.LEAVE_ROOM;
            case Kick m -> Protocol.KICK;
            case Invite m -> Protocol.INVITE;
            case InviteReply m -> Protocol.INVITE_REPLY;
            case Input m -> Protocol.INPUT;
            case LeaveGame m -> Protocol.LEAVE_GAME;
        };
    }

    private void register(ClientConnection client, String rawName) {
        if (players.containsKey(client)) {
            client.send(new HelloFailed(HelloFailReason.ALREADY_REGISTERED));
            return;
        }
        String nickname = rawName.strip();
        if (!Nicknames.isValid(nickname)) {
            client.send(new HelloFailed(HelloFailReason.INVALID_NICKNAME));
            return;
        }
        if (playersByName.containsKey(nickname)) {
            client.send(new HelloFailed(HelloFailReason.DUPLICATE_NICKNAME));
            return;
        }
        PlayerSession player = new PlayerSession(client, nickname);
        players.put(client, player);
        playersByName.put(nickname, player);
        playersByToken.put(player.token.toString(), player);
        client.send(new Welcome(player.token.toString()));
        publishUsers();
        logConnection(nickname, "님이 접속했습니다.");
    }

    private void reconnect(ClientConnection client, String token) {
        PlayerSession player = playersByToken.get(token);
        long now = System.nanoTime();
        if (players.containsKey(client) || player == null || player.room == null || !player.room.started()) {
            client.send(new ReconnectFailed(false));
            return;
        }
        if (player.connection != null) {
            if (isResponsive(player, now)) {
                client.send(new ReconnectFailed(true));
                return;
            }
            // 이전 소켓의 늦은 종료 이벤트는 연결 맵에서 더 이상 플레이어를 찾지 못한다.
            disconnect(player.connection, false);
        } else if (player.reconnectUntil == 0 || now - player.reconnectUntil >= 0) {
            client.send(new ReconnectFailed(false));
            return;
        }

        player.connection = client;
        player.epoch++;
        player.lastSeen = now;
        player.reconnectUntil = 0;
        players.put(client, player);
        Room room = player.room;
        // 새 소켓은 경기 메타데이터를 받은 뒤에 첫 상태 스냅샷을 받는다.
        client.send(new Welcome(token));
        client.send(room.snapshot());
        client.send(room.gameStart(room.host == player ? 0 : 1));
        updateGameConnections(room, now);
        publishUsers();
    }

    private void createRoom(PlayerSession player, CreateRoom request) {
        if (player.room != null) {
            fail(player.connection, Protocol.CREATE_ROOM, RoomFailReason.ALREADY_IN_ROOM);
            return;
        }
        GameMap map = GameMap.fromWire(request.map());
        if (!Room.validScore(request.targetScore()) || map == null) {
            fail(player.connection, Protocol.CREATE_ROOM, RoomFailReason.INVALID_SETTINGS);
            return;
        }
        openRoom(player, request.targetScore(), request.isPublic(), map);
        publishMembership();
    }

    private Room openRoom(PlayerSession player, int targetScore, boolean isPublic, GameMap map) {
        Room room = new Room(newCode(), player, targetScore, isPublic, map);
        rooms.put(room.code, room);
        player.room = room;
        room.broadcast();
        return room;
    }

    private String newCode() {
        String code;
        do {
            StringBuilder builder = new StringBuilder(5);
            for (int i = 0; i < 5; i++) {
                builder.append(CODE_CHARACTERS.charAt(random.nextInt(CODE_CHARACTERS.length())));
            }
            code = builder.toString();
        } while (rooms.containsKey(code));
        return code;
    }

    private void joinRoom(PlayerSession player, String code) {
        if (player.room != null) {
            fail(player.connection, Protocol.JOIN_ROOM, RoomFailReason.ALREADY_IN_ROOM);
            return;
        }
        Room room = rooms.get(code.strip().toUpperCase(Locale.ROOT));
        if (room == null) {
            rejectLobbyJoin(player, RoomFailReason.NOT_FOUND);
            return;
        }
        if (room.started()) {
            rejectLobbyJoin(player, RoomFailReason.STARTED);
            return;
        }
        if (room.guest != null) {
            rejectLobbyJoin(player, RoomFailReason.FULL);
            return;
        }
        // 마지막 자리 검사와 배정이 한 이벤트 안에서 끝난다.
        seatGuest(player, room);
        publishMembership();
    }

    private void seatGuest(PlayerSession player, Room room) {
        room.guest = player;
        room.guestReady = false;
        player.room = room;
        room.broadcast();
    }

    private void invite(PlayerSession sender, String name) {
        Room room = sender.room;
        if (room != null) {
            RoomFailReason reason = room.started() ? RoomFailReason.STARTED
                    : room.host != sender ? RoomFailReason.HOST_ONLY
                    : room.guest != null ? RoomFailReason.FULL : null;
            if (reason != null) {
                fail(sender.connection, Protocol.INVITE, reason);
                return;
            }
        }

        PlayerSession recipient = playersByName.get(name.strip());
        if (recipient == null) {
            fail(sender.connection, Protocol.INVITE, RoomFailReason.NO_SUCH_USER);
            return;
        }
        long now = System.nanoTime();
        Long retryAt = declineCooldowns.get(new InvitePair(sender, recipient));
        if (recipient == sender || recipient.room != null || activeInvitation(recipient, now) != null
                || (retryAt != null && now - retryAt < 0)) {
            fail(sender.connection, Protocol.INVITE, RoomFailReason.USER_BUSY);
            return;
        }

        boolean created = room == null;
        if (created) {
            room = openRoom(sender, INVITE_ROOM_SCORE, false, GameMap.CLASSIC);
        }
        invitations.put(recipient, new PendingInvite(sender, recipient, room, System.nanoTime() + INVITE_NANOS));
        recipient.connection.send(new Invited(sender.nickname, INVITE_SECONDS));
        if (created) {
            publishMembership();
        }
    }

    private void replyToInvite(PlayerSession recipient, InviteReply reply) {
        long now = System.nanoTime();
        PendingInvite invite = activeInvitation(recipient, now);
        if (invite == null || !invite.sender.nickname.equalsIgnoreCase(reply.inviter())) {
            fail(recipient.connection, Protocol.INVITE_REPLY, RoomFailReason.NO_SUCH_INVITE);
            return;
        }
        invitations.remove(recipient);
        if (!reply.accept()) {
            declineCooldowns.put(new InvitePair(invite.sender, recipient), now + DECLINE_COOLDOWN_NANOS);
            invite.sender.connection.send(new InviteResult(recipient.nickname, InviteOutcome.DECLINED));
            return;
        }

        seatGuest(recipient, invite.room);
        invite.sender.connection.send(new InviteResult(recipient.nickname, InviteOutcome.ACCEPTED));
        publishMembership();
    }

    private PendingInvite activeInvitation(PlayerSession recipient, long now) {
        PendingInvite invite = invitations.get(recipient);
        if (invite != null && (now - invite.expiresAt >= 0 || !isAvailable(invite))) {
            invitations.remove(recipient);
            notifyCancelled(invite, now - invite.expiresAt >= 0);
            return null;
        }
        return invite;
    }

    private void expireInvitations(long now) {
        invitations.values().removeIf(invite -> {
            if (now - invite.expiresAt < 0) {
                return false;
            }
            notifyCancelled(invite, true);
            return true;
        });
        declineCooldowns.values().removeIf(retryAt -> now - retryAt >= 0);
    }

    private void cancelUnavailableInvitations() {
        long now = System.nanoTime();
        invitations.values().removeIf(invite -> {
            if (isAvailable(invite)) {
                return false;
            }
            notifyCancelled(invite, now - invite.expiresAt >= 0);
            return true;
        });
    }

    private boolean isAvailable(PendingInvite invite) {
        return invite.sender.room == invite.room && invite.room.host == invite.sender
                && invite.room.guest == null && !invite.room.started()
                && players.containsKey(invite.sender.connection)
                && invite.recipient.room == null && players.containsKey(invite.recipient.connection);
    }

    private void notifyCancelled(PendingInvite invite, boolean expired) {
        if (players.containsKey(invite.recipient.connection)) {
            invite.recipient.connection.send(new InviteCancelled(invite.sender.nickname));
        }
        if (players.containsKey(invite.sender.connection)) {
            if (expired) {
                invite.sender.connection.send(new InviteResult(invite.recipient.nickname, InviteOutcome.EXPIRED));
            } else {
                fail(invite.sender.connection, Protocol.INVITE, RoomFailReason.NO_SUCH_INVITE);
            }
        }
    }

    private void rejectLobbyJoin(PlayerSession player, RoomFailReason reason) {
        // 같은 로비 이벤트에서 실패 이유를 먼저 보내고 현재 목록을 이어서 보낸다.
        fail(player.connection, Protocol.JOIN_ROOM, reason);
        player.connection.send(roomList());
    }

    private Room requireRoom(PlayerSession player, String command) {
        if (player.room == null) {
            fail(player.connection, command, RoomFailReason.NOT_IN_ROOM);
        }
        return player.room;
    }

    private Room requireWaitingRoom(PlayerSession player, String command) {
        Room room = requireRoom(player, command);
        if (room != null && room.started()) {
            fail(player.connection, command, RoomFailReason.STARTED);
            return null;
        }
        return room;
    }

    private void kick(PlayerSession player, String name) {
        Room room = requireWaitingRoom(player, Protocol.KICK);
        if (room == null) {
            return;
        }
        if (room.host != player) {
            fail(player.connection, Protocol.KICK, RoomFailReason.HOST_ONLY);
            return;
        }
        PlayerSession guest = room.guest;
        if (guest == null || guest != playersByName.get(name.strip())) {
            fail(player.connection, Protocol.KICK, RoomFailReason.NO_SUCH_USER);
            return;
        }

        leaveRoom(guest);
        guest.connection.send(new RoomLeft());
        publishMembership();
    }

    private void setReady(PlayerSession player, boolean ready) {
        Room room = requireWaitingRoom(player, Protocol.READY);
        if (room == null) {
            return;
        }
        if (room.host == player) {
            fail(player.connection, Protocol.READY, RoomFailReason.GUEST_ONLY);
            return;
        }
        room.guestReady = ready;
        room.broadcast();
    }

    private void changeSettings(PlayerSession player, Settings request) {
        Room room = requireWaitingRoom(player, Protocol.SETTINGS);
        if (room == null) {
            return;
        }
        if (room.host != player) {
            fail(player.connection, Protocol.SETTINGS, RoomFailReason.HOST_ONLY);
            return;
        }
        GameMap map = GameMap.fromWire(request.map());
        if (!Room.validScore(request.targetScore()) || map == null) {
            fail(player.connection, Protocol.SETTINGS, RoomFailReason.INVALID_SETTINGS);
            return;
        }
        if (room.targetScore != request.targetScore() || room.isPublic != request.isPublic() || room.map != map) {
            room.targetScore = request.targetScore();
            room.isPublic = request.isPublic();
            room.map = map;
            room.guestReady = false;
        }
        room.broadcast();
        publishRooms();
    }

    private void startGame(PlayerSession player) {
        Room room = requireWaitingRoom(player, Protocol.START);
        if (room == null) {
            return;
        }
        if (room.host != player) {
            fail(player.connection, Protocol.START, RoomFailReason.HOST_ONLY);
            return;
        }
        if (room.guest == null || !room.guestReady) {
            fail(player.connection, Protocol.START, RoomFailReason.NOT_READY);
            return;
        }
        room.host.lastSeen = room.guest.lastSeen = System.nanoTime();
        room.game = new GameRoom(room, result -> events.add(() -> finishGame(room, result)));
        room.broadcast();
        room.host.connection.send(room.gameStart(0));
        room.guest.connection.send(room.gameStart(1));
        publishRooms();
        room.game.start();
    }

    private void finishGame(Room room, GameOver result) {
        PlayerSession host = room.host;
        PlayerSession guest = room.guest;
        boolean hostConnected = players.containsKey(host.connection);
        boolean guestConnected = players.containsKey(guest.connection);
        if (hostConnected) {
            host.connection.send(result);
        }
        if (guestConnected) {
            guest.connection.send(result);
        }
        room.game = null;
        room.guestReady = false;
        if (!hostConnected) {
            forget(host);
            leaveRoom(host);
        }
        if (!guestConnected) {
            forget(guest);
            leaveRoom(guest);
        }
        if (hostConnected && guestConnected) {
            room.broadcast();
        }
        publishMembership();
    }

    private void leaveRoom(PlayerSession player) {
        Room room = player.room;
        if (room == null) {
            return;
        }
        player.room = null;
        if (room.host == player) {
            room.host = room.guest;
        }
        room.guest = null;
        room.guestReady = false;
        if (room.host == null) {
            rooms.remove(room.code);
        } else {
            room.broadcast();
        }
    }

    private RoomList roomList() {
        return new RoomList(rooms.values().stream()
                .filter(room -> room.isPublic && !room.started())
                .map(Room::summary).toList());
    }

    private void publishRooms() {
        RoomList list = roomList();
        for (PlayerSession player : players.values()) {
            if (player.watchingRooms && player.room == null) {
                player.connection.send(list);
            }
        }
    }

    private void publishUsers() {
        List<String> names = playersByName.values().stream()
                .filter(player -> player.room == null)
                .map(player -> player.nickname).toList();
        UserList list = new UserList(names);
        for (PlayerSession player : players.values()) {
            player.connection.send(list);
        }
    }

    private void publishMembership() {
        cancelUnavailableInvitations();
        publishRooms();
        publishUsers();
    }

    private static void fail(ClientConnection client, String command, RoomFailReason reason) {
        client.send(new RoomFailed(command, reason));
    }

    private void disconnect(ClientConnection client, boolean intentional) {
        PlayerSession player = players.remove(client);
        if (player != null) {
            client.closeTransport();
            player.connection = null;
            Room room = player.room;
            if (room != null && room.started()) {
                long now = System.nanoTime();
                if (intentional) {
                    room.game.forfeit(room.host == player ? 0 : 1);
                } else {
                    player.reconnectUntil = now + RECONNECT_GRACE_NANOS;
                }
                updateGameConnections(room, now);
            } else {
                forget(player);
                leaveRoom(player);
            }
            logConnection(player.nickname, "님이 접속을 종료했습니다.");
            publishMembership();
        }
    }

    private void forget(PlayerSession player) {
        playersByName.remove(player.nickname);
        playersByToken.remove(player.token.toString());
    }

    private void checkGameConnections(long now) {
        for (Room room : rooms.values()) {
            if (room.started()) {
                checkGamePlayer(room, room.host, 0, now);
                checkGamePlayer(room, room.guest, 1, now);
                updateGameConnections(room, now);
            }
        }
    }

    private void checkGamePlayer(Room room, PlayerSession player, int side, long now) {
        if (player.connection != null && now - player.lastSeen >= DROP_AFTER_NANOS) {
            disconnect(player.connection, false);
        }
        if (player.reconnectUntil != 0 && now - player.reconnectUntil >= 0) {
            room.game.forfeit(side);
        }
    }

    private static boolean isResponsive(PlayerSession player, long now) {
        return player.connection != null && now - player.lastSeen < PAUSE_AFTER_NANOS;
    }

    private static void updateGameConnections(Room room, long now) {
        PlayerSession host = room.host;
        PlayerSession guest = room.guest;
        room.game.updateConnections(new GameRoom.Link(host.connection, host.epoch),
                new GameRoom.Link(guest.connection, guest.epoch),
                !isResponsive(host, now) || !isResponsive(guest, now));
    }

    private void logConnection(String nickname, String message) {
        String displayName = nickname.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ");
        System.out.println(displayName + message);
    }
}
