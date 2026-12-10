package hockey.common.physics;

import hockey.common.rules.MatchEngine;

import java.util.List;
import java.util.Random;

import static hockey.common.physics.PhysicsConstants.*;

/** 맵(크기·장애물)과 장애물 충돌 검증. main을 실행하면 실패 시 예외로 끝난다. */
public final class GameMapSelfTest {

    public static void main(String[] args) {
        wireNames();
        classicIsUnchanged();
        mapsAreRotationSymmetric();
        startAndServeSpotsAreClear();
        bumperKicksPuckAway();
        slantedWallDeflectsStraightShot();
        malletCannotEnterObstacle();
        randomPlayStaysOutOfObstaclesAndDeterministic();
        System.out.println("GameMapSelfTest: 모두 통과");
    }

    private static void wireNames() {
        for (GameMap map : GameMap.values()) {
            check(GameMap.fromWire(map.name()) == map, map + " 이름으로 다시 찾기");
        }
        check(GameMap.fromWire("classic") == null, "대소문자가 다르면 모르는 맵");
        check(GameMap.fromWire("NOPE") == null && GameMap.fromWire(null) == null, "모르는 맵은 null");
    }

    /** 기본 맵은 맵이 생기기 전 상수와 같다(서버가 아직 맵을 모르는 동안에도 같은 경기). */
    private static void classicIsUnchanged() {
        GameMap m = GameMap.CLASSIC;
        check(m.width() == FIELD_WIDTH && m.height() == FIELD_HEIGHT, "기본 맵 크기");
        check(m.goalLeft() == GOAL_LEFT && m.goalRight() == GOAL_RIGHT, "기본 맵 골대");
        check(m.obstacles().isEmpty(), "기본 맵은 장애물 없음");
        check(new GameState().map == GameMap.CLASSIC, "맵 없이 만든 상태는 기본 맵");
    }

    /** 1번 플레이어 화면은 180도 돌려 그리므로, 돌린 장애물 모음이 원래와 같아야 두 사람이 같은 경기장을 본다. */
    private static void mapsAreRotationSymmetric() {
        for (GameMap map : GameMap.values()) {
            for (Obstacle o : map.obstacles()) {
                Obstacle r = o.rotated(map.width(), map.height());
                boolean found = map.obstacles().stream().anyMatch(x -> same(x, r) || same(x, swapEnds(r)));
                check(found, map + ": 돌린 짝이 없는 장애물 " + o);
            }
            check(map.goalLeft() + map.goalRight() == map.width(), map + ": 골대가 가운데");
        }
    }

    /** 말렛 출발 자리와 서브 자리(퍽)가 장애물과 겹치거나 바로 붙어 있지 않다. */
    private static void startAndServeSpotsAreClear() {
        double[] p = new double[2];
        for (GameMap map : GameMap.values()) {
            GameState s = new GameState(map);
            for (Obstacle o : map.obstacles()) {
                for (int i = 0; i < 2; i++) {
                    check(o.closest(s.malletX[i], s.malletY[i], p) > o.radius() + MALLET_RADIUS + 20,
                            map + ": 말렛 " + i + " 출발 자리가 장애물에 붙음");
                    s.placePuckForServe(i);
                    check(o.closest(s.puckX, s.puckY, p) > o.radius() + MALLET_RADIUS + PUCK_RADIUS + 20,
                            map + ": 서브 자리 " + i + " 옆에 장애물이 있어 말렛이 들어갈 틈이 없음");
                }
            }
        }
    }

    /** 느리게 다가온 퍽도 범퍼에 맞으면 최소 kick 속도로 튕겨 나간다. */
    private static void bumperKicksPuckAway() {
        GameState s = new GameState(GameMap.BUMPER);
        Obstacle center = GameMap.BUMPER.obstacles().get(0);
        check(center.isBumper() && center.ax() == GameMap.BUMPER.width() / 2, "가운데 범퍼");
        s.puckX = center.ax();
        s.puckY = center.ay() + 120;
        s.puckVx = 0;
        s.puckVy = -200;
        int events = 0;
        for (int tick = 0; tick < 60 && (events & Physics.EVENT_BUMPER_HIT) == 0; tick++) {
            events |= idle(s);
        }
        check((events & Physics.EVENT_BUMPER_HIT) != 0, "범퍼에 맞아야 함");
        check((events & Physics.EVENT_WALL_HIT) == 0, "범퍼는 벽 이벤트가 아님");
        check(s.puckVy > center.kick() * 0.98, "범퍼가 퍽을 튕겨 냄: " + s.puckVy);
    }

    /** 요새의 골대 앞 벽은 비스듬해서, 골대로 곧게 가던 퍽이 옆으로 꺾이고 느려진다. */
    private static void slantedWallDeflectsStraightShot() {
        GameMap map = GameMap.FORTRESS;
        GameState s = new GameState(map);
        s.malletX[0] = MALLET_RADIUS + 10; // 말렛은 길에서 치움
        s.malletY[0] = map.height() - MALLET_RADIUS - 10;
        s.puckX = map.width() / 2;
        s.puckY = map.height() * 0.7;
        s.puckVx = 0;
        s.puckVy = 1000;
        int events = 0;
        for (int tick = 0; tick < 30 && (events & Physics.EVENT_WALL_HIT) == 0; tick++) {
            events |= idle(s);
        }
        check((events & Physics.EVENT_WALL_HIT) != 0, "벽에 맞아야 함");
        check((events & Physics.EVENT_GOAL_MASK) == 0, "정면 슛은 골이 되지 않음");
        check(s.puckVy < 0, "벽에 맞으면 위로 돌아감");
        check(Math.abs(s.puckVx) > 100, "비스듬한 벽이라 옆으로 꺾임: " + s.puckVx);
        check(Math.hypot(s.puckVx, s.puckVy) < 1000 * WALL_RESTITUTION, "벽에 맞으면 느려짐");
    }

    /** 말렛을 장애물 한가운데로 끌어도 장애물 밖에 머문다. */
    private static void malletCannotEnterObstacle() {
        double[] p = new double[2];
        for (GameMap map : List.of(GameMap.BUMPER, GameMap.FORTRESS)) {
            for (Obstacle o : map.obstacles()) {
                double tx = (o.ax() + o.bx()) / 2;
                double ty = (o.ay() + o.by()) / 2;
                int player = ty > map.centerY() ? 0 : ty < map.centerY() ? 1 : 0;
                GameState s = new GameState(map);
                s.puckX = 30;
                s.puckY = map.centerY() + (player == 0 ? 300 : -300); // 퍽은 길에서 치움
                for (int tick = 0; tick < 60; tick++) {
                    if (player == 0) {
                        Physics.step(s, tx, ty, s.malletX[1], s.malletY[1]);
                    } else {
                        Physics.step(s, s.malletX[0], s.malletY[0], tx, ty);
                    }
                    double d = o.closest(s.malletX[player], s.malletY[player], p);
                    check(d >= o.radius() + MALLET_RADIUS - 1e-6, map + ": 말렛이 장애물에 들어감 " + o + " (tick " + tick + ")");
                }
            }
        }
    }

    /**
     * 무작위로(가끔은 퍽을 쫓아) 오래 경기해도 퍽·말렛이 장애물과 경기장 밖으로 나가지 않고,
     * 같은 입력이면 두 엔진이 똑같이 진행한다(서버·클라이언트 예측이 같은 결과를 내야 하므로).
     */
    private static void randomPlayStaysOutOfObstaclesAndDeterministic() {
        double[] p = new double[2];
        for (GameMap map : GameMap.values()) {
            MatchEngine a = new MatchEngine(99, map, new Random(7));
            MatchEngine b = new MatchEngine(99, map, new Random(7));
            Random inputs = new Random(map.ordinal() + 11);
            double x0 = 0, y0 = 0, x1 = 0, y1 = 0;
            int bumperHits = 0;
            for (int tick = 0; tick < 20_000; tick++) {
                if (tick % 20 == 0) {
                    boolean chase = inputs.nextInt(3) > 0;
                    GameState s = a.state();
                    x0 = chase ? s.puckX : inputs.nextDouble() * map.width();
                    y0 = chase ? s.puckY + 20 : inputs.nextDouble() * map.height();
                    x1 = chase ? s.puckX : inputs.nextDouble() * map.width();
                    y1 = chase ? s.puckY - 20 : inputs.nextDouble() * map.height();
                }
                int events = a.tick(x0, y0, x1, y1);
                b.tick(x0, y0, x1, y1);
                if ((events & Physics.EVENT_BUMPER_HIT) != 0) {
                    bumperHits++;
                }
                GameState s = a.state();
                check(s.puckX >= PUCK_RADIUS - 1e-6 && s.puckX <= map.width() - PUCK_RADIUS + 1e-6
                        && s.puckY >= -PUCK_RADIUS && s.puckY <= map.height() + PUCK_RADIUS,
                        map + ": 퍽이 경기장 밖 (tick " + tick + ")");
                for (Obstacle o : map.obstacles()) {
                    check(o.closest(s.puckX, s.puckY, p) >= o.radius() + PUCK_RADIUS - 1e-6,
                            map + ": 퍽이 장애물 안 (tick " + tick + ")");
                    for (int i = 0; i < 2; i++) {
                        check(o.closest(s.malletX[i], s.malletY[i], p) >= o.radius() + MALLET_RADIUS - 1e-6,
                                map + ": 말렛 " + i + "이 장애물 안 (tick " + tick + ")");
                    }
                }
                check(s.malletY[0] >= map.centerY() + MALLET_RADIUS - 1e-6
                        && s.malletY[1] <= map.centerY() - MALLET_RADIUS + 1e-6, map + ": 말렛이 중앙선을 넘음");
                check(a.snapshot().equals(b.snapshot()), map + ": 같은 입력인데 결과가 다름 (tick " + tick + ")");
            }
            if (map == GameMap.BUMPER) {
                check(bumperHits > 0, "범퍼 맵에서 범퍼에 한 번도 안 맞음");
            }
            check(a.score(0) + a.score(1) > 0, map + ": 오래 해도 골이 하나도 안 남");
        }
    }

    private static int idle(GameState s) {
        return Physics.step(s, s.malletX[0], s.malletY[0], s.malletX[1], s.malletY[1]);
    }

    private static Obstacle swapEnds(Obstacle o) {
        return new Obstacle(o.bx(), o.by(), o.ax(), o.ay(), o.radius(), o.kick());
    }

    private static boolean same(Obstacle a, Obstacle b) {
        return Math.abs(a.ax() - b.ax()) < 1e-9 && Math.abs(a.ay() - b.ay()) < 1e-9
                && Math.abs(a.bx() - b.bx()) < 1e-9 && Math.abs(a.by() - b.by()) < 1e-9
                && a.radius() == b.radius() && a.kick() == b.kick();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
