package hockey.common.physics;

import java.util.ArrayList;
import java.util.List;

/**
 * 경기장 종류. 크기·골대 폭·장애물을 정한다. 서버와 클라이언트가 같은 값을 쓰도록 common에 둔다.
 *
 * 메시지에는 enum 이름(CLASSIC 등)을 UTF 문자열로 담는다({@link #fromWire}).
 *
 * 모든 맵은 경기장 가운데를 중심으로 180도 돌려도 같은 모양이다. 1번 플레이어 화면은 180도 돌려 그리므로,
 * 이 대칭이 있어야 두 사람이 똑같은 경기장을 보고 어느 쪽도 유리하지 않다. 장애물은 아래쪽(플레이어 0 진영)
 * 것만 적고 위쪽은 돌려서 만든다.
 */
public enum GameMap {
    /** 처음부터 쓰던 경기장. 장애물 없음. */
    CLASSIC(PhysicsConstants.FIELD_WIDTH, PhysicsConstants.FIELD_HEIGHT, PhysicsConstants.GOAL_WIDTH, List.of()),

    /**
     * 둥근 범퍼가 퍽을 세게 튕겨 내는 맵. 가운데 큰 범퍼 하나와 진영마다 작은 범퍼 둘.
     * 서브 자리(진영 한가운데)와 말렛 출발 자리는 범퍼에서 200px 넘게 떨어져 있다.
     */
    BUMPER(760, 1200, 240, symmetric(760, 1200,
            List.of(Obstacle.bumper(380, 600, 36, Constants.BUMPER_KICK)),
            List.of(Obstacle.bumper(180, 780, 30, Constants.BUMPER_KICK),
                    Obstacle.bumper(580, 780, 30, Constants.BUMPER_KICK)))),

    /**
     * 골대 앞을 비스듬한 벽이 막는 맵. 정면 슛은 벽에 막히고, 벽 옆 틈을 노리거나 옆벽에 맞혀 꺾어 넣어야 한다.
     * 벽과 골라인 사이(약 150px)는 말렛(지름 68px)이 들어가 지킬 수 있는 넓이다.
     * 중앙선 양쪽 끝의 기둥은 옆벽을 타고 올라가는 퍽을 가운데로 꺾는다.
     */
    FORTRESS(760, 1200, 240, symmetric(760, 1200,
            List.of(),
            List.of(Obstacle.wall(290, 990, 470, 1040, 10),
                    Obstacle.bumper(150, 600, 22, 0)))),
    ;

    private final double width;
    private final double height;
    private final double goalWidth;
    private final List<Obstacle> obstacles;

    GameMap(double width, double height, double goalWidth, List<Obstacle> obstacles) {
        this.width = width;
        this.height = height;
        this.goalWidth = goalWidth;
        this.obstacles = List.copyOf(obstacles);
    }

    /**
     * center는 그대로, lower는 돌린 짝을 하나씩 더한다. center에는 스스로 180도 대칭인 것(경기장 가운데의 원)만 넣는다.
     * lower에 중앙선 위의 것을 넣으면 반대쪽 끝에 짝이 생긴다(요새의 기둥).
     */
    private static List<Obstacle> symmetric(double width, double height, List<Obstacle> center, List<Obstacle> lower) {
        List<Obstacle> all = new ArrayList<>(center);
        for (Obstacle o : lower) {
            all.add(o);
            all.add(o.rotated(width, height));
        }
        return all;
    }

    /** 메시지로 받은 이름. 모르는 이름이면 null(서버는 INVALID_SETTINGS로 거절한다). */
    public static GameMap fromWire(String value) {
        for (GameMap map : values()) {
            if (map.name().equals(value)) {
                return map;
            }
        }
        return null;
    }

    public double width() {
        return width;
    }

    public double height() {
        return height;
    }

    public double goalWidth() {
        return goalWidth;
    }

    public double goalLeft() {
        return (width - goalWidth) / 2;
    }

    public double goalRight() {
        return (width + goalWidth) / 2;
    }

    /** 중앙선의 y. 이 선을 기준으로 진영을 나눈다. */
    public double centerY() {
        return height / 2;
    }

    public List<Obstacle> obstacles() {
        return obstacles;
    }

    /** enum 상수 초기화에서 쓰는 값. enum의 static 필드는 상수보다 늦게 만들어져 따로 둔다. */
    private static final class Constants {
        /** 범퍼에 맞은 퍽이 튕겨 나가는 최소 속도(px/s). 퍽 최고 속도(2200)의 약 40%. */
        static final double BUMPER_KICK = 900;
    }
}
