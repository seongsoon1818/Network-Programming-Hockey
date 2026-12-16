package hockey.common.physics;

/**
 * 경기장 안의 장애물. 선분 (ax, ay)–(bx, by)에서 radius 안쪽이 막힌다(양 끝이 둥근 막대).
 * 두 끝이 같으면 반지름 radius인 원이다.
 *
 * @param kick 0이면 벽처럼 튕기며 속도가 줄어든다({@link PhysicsConstants#WALL_RESTITUTION}).
 *             0보다 크면 범퍼다. 속도를 줄이지 않고, 튕겨 나가는 속도가 적어도 이 값(px/s)이 되게 밀어낸다.
 */
public record Obstacle(double ax, double ay, double bx, double by, double radius, double kick) {

    public static Obstacle wall(double ax, double ay, double bx, double by, double radius) {
        return new Obstacle(ax, ay, bx, by, radius, 0);
    }

    public static Obstacle bumper(double x, double y, double radius, double kick) {
        return new Obstacle(x, y, x, y, radius, kick);
    }

    public boolean isBumper() {
        return kick > 0;
    }

    /** 경기장 가운데를 중심으로 180도 돌린 장애물. 두 플레이어가 같은 모양을 보도록 맵은 이 대칭을 지킨다. */
    Obstacle rotated(double width, double height) {
        return new Obstacle(width - ax, height - ay, width - bx, height - by, radius, kick);
    }

    /**
     * 점 (x, y)에서 가장 가까운 선분 위의 점을 out[0], out[1]에 넣고, 그 점까지의 거리를 돌려준다.
     */
    public double closest(double x, double y, double[] out) {
        double dx = bx - ax;
        double dy = by - ay;
        double lengthSq = dx * dx + dy * dy;
        double t = lengthSq < 1e-12 ? 0 : ((x - ax) * dx + (y - ay) * dy) / lengthSq;
        t = Math.max(0, Math.min(1, t));
        out[0] = ax + dx * t;
        out[1] = ay + dy * t;
        return Math.hypot(x - out[0], y - out[1]);
    }
}
