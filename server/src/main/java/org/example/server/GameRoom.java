package org.example.server;

import hockey.common.protocol.Message.GameOver;
import hockey.common.protocol.Message.GameOverReason;
import hockey.common.protocol.Message.Input;
import hockey.common.protocol.Message.MatchStatus;
import hockey.common.protocol.Message.Reply;
import hockey.common.protocol.Message.State;
import hockey.common.protocol.Protocol;
import hockey.common.rules.MatchEngine;
import hockey.common.rules.MatchSnapshot;

import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

import static hockey.common.physics.PhysicsConstants.FIELD_HEIGHT;
import static hockey.common.physics.PhysicsConstants.FIELD_WIDTH;
import static hockey.common.physics.PhysicsConstants.TICK_RATE;

/** 한 경기의 물리와 점수는 이 경기 스레드에서만 변경한다. */
final class GameRoom implements Runnable {
    private static final long TICK_NANOS = 1_000_000_000L / TICK_RATE;
    record Link(ClientConnection connection, long epoch) {}
    private record Links(Link host, Link guest, boolean paused) {}
    private record PlayerInput(long epoch, Input input) {}

    private final MatchEngine engine;
    private final Consumer<GameOver> onFinished;
    private final AtomicReferenceArray<PlayerInput> inputs = new AtomicReferenceArray<>(2);
    private final ConcurrentLinkedQueue<Links> connectionChanges = new ConcurrentLinkedQueue<>();
    private final Thread thread;
    // 요청 상태는 로비 스레드가, 실제 경기 송신 대상은 경기 스레드가 관리한다.
    private Links requestedLinks;
    private Links links;
    // 로비 스레드만 이 값을 쓴다. 먼저 들어온 기권 요청을 유지한다.
    private volatile int forfeitingSide = -1;

    GameRoom(Room room, Consumer<GameOver> onFinished) {
        links = new Links(new Link(room.host.connection, room.host.epoch),
                new Link(room.guest.connection, room.guest.epoch), false);
        requestedLinks = links;
        engine = new MatchEngine(room.targetScore, new Random());
        this.onFinished = onFinished;
        thread = new Thread(this, "game-" + room.code);
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    void updateConnections(Link host, Link guest, boolean paused) {
        Links update = new Links(host, guest, paused);
        if (!update.equals(requestedLinks)) {
            requestedLinks = update;
            connectionChanges.add(update);
        }
    }

    void input(int side, long epoch, Input input) {
        PlayerInput previous = inputs.get(side);
        if (input.seq() >= 0 && (previous == null || previous.epoch != epoch || input.seq() > previous.input.seq())
                && Double.isFinite(input.x()) && Double.isFinite(input.y())) {
            // 공용 Physics가 각 진영을 제한한다. 먼저 좌표를 경기장 범위에 둔다.
            inputs.set(side, new PlayerInput(epoch, new Input(input.seq(),
                    Math.clamp(input.x(), 0, FIELD_WIDTH), Math.clamp(input.y(), 0, FIELD_HEIGHT))));
        }
    }

    void forfeit(int side) {
        if (forfeitingSide < 0) {
            forfeitingSide = side;
            LockSupport.unpark(thread);
        }
    }

    @Override
    public void run() {
        MatchSnapshot snapshot = engine.snapshot();
        sendState(snapshot, null, null);
        PlayerInput appliedHost = null;
        PlayerInput appliedGuest = null;
        long resumeAt = 0;
        int status = MatchStatus.PLAYING;
        long nextTick = System.nanoTime() + TICK_NANOS;
        while (engine.phase() != MatchEngine.Phase.FINISHED) {
            int loser = forfeitingSide;
            if (loser >= 0) {
                engine.forfeit(loser);
                break;
            }
            long remaining = nextTick - System.nanoTime();
            if (remaining > 0) {
                LockSupport.parkNanos(remaining);
                continue;
            }
            long now = System.nanoTime();
            boolean linksChanged = false;
            for (Links update; (update = connectionChanges.poll()) != null; ) {
                if (update.paused) {
                    resumeAt = 0;
                } else if (links.paused) {
                    resumeAt = now + TimeUnit.SECONDS.toNanos(Protocol.RESUME_SECONDS);
                }
                links = update;
                linksChanged = true;
            }
            int nextStatus = MatchStatus.PLAYING;
            if (links.paused) {
                nextStatus = MatchStatus.WAITING;
            } else if (resumeAt != 0 && resumeAt - now > 0) {
                nextStatus = (int) Math.ceil((resumeAt - now) / 1_000_000_000.0);
            }
            if (linksChanged || nextStatus != status) {
                send(links.host, new MatchStatus(nextStatus));
                send(links.guest, new MatchStatus(nextStatus));
                status = nextStatus;
            }
            if (status == MatchStatus.PLAYING) {
                PlayerInput first = inputs.get(0);
                PlayerInput second = inputs.get(1);
                appliedHost = belongsTo(first, links.host) ? first : null;
                appliedGuest = belongsTo(second, links.guest) ? second : null;
                Input host = appliedHost == null ? null : appliedHost.input;
                Input guest = appliedGuest == null ? null : appliedGuest.input;
                engine.tick(host == null ? snapshot.mallet0X() : host.x(),
                        host == null ? snapshot.mallet0Y() : host.y(),
                        guest == null ? snapshot.mallet1X() : guest.x(),
                        guest == null ? snapshot.mallet1Y() : guest.y());
                snapshot = engine.snapshot();
            }
            sendState(snapshot, appliedHost, appliedGuest);
            nextTick += TICK_NANOS;
            now = System.nanoTime();
            if (now - nextTick >= 3 * TICK_NANOS) {
                nextTick = now + TICK_NANOS;
            }
        }
        onFinished.accept(new GameOver(engine.winner(), engine.score(0), engine.score(1),
                engine.forfeited() ? GameOverReason.FORFEIT : GameOverReason.NORMAL));
    }

    private void sendState(MatchSnapshot snapshot, PlayerInput first, PlayerInput second) {
        send(links.host, new State(belongsTo(first, links.host) ? first.input.seq() : -1, snapshot));
        send(links.guest, new State(belongsTo(second, links.guest) ? second.input.seq() : -1, snapshot));
    }

    private static boolean belongsTo(PlayerInput input, Link link) {
        return input != null && input.epoch == link.epoch;
    }

    private static void send(Link link, Reply reply) {
        if (link.connection != null) {
            link.connection.send(reply);
        }
    }
}
