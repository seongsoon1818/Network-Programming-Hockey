package hockey.common.physics;

import static hockey.common.physics.PhysicsConstants.MALLET_RADIUS;

/** 한 틱의 물리 상태. 점수·시간 같은 경기 규칙은 여기 두지 않는다. */
public final class GameState {
    /** 경기장. 판 중간에 바뀌지 않는다. */
    public final GameMap map;

    public double puckX, puckY, puckVx, puckVy;

    /** 인덱스 = 플레이어 번호(0: 아래, 1: 위). */
    public final double[] malletX = new double[2];
    public final double[] malletY = new double[2];
    public final double[] malletVx = new double[2];
    public final double[] malletVy = new double[2];

    /** 기본 경기장({@link GameMap#CLASSIC}). */
    public GameState() {
        this(GameMap.CLASSIC);
    }

    public GameState(GameMap map) {
        if (map == null) {
            throw new IllegalArgumentException("맵이 없습니다");
        }
        this.map = map;
        reset();
    }

    /** 퍽은 중앙, 말렛은 각자 골대 앞으로. */
    public void reset() {
        resetPuck();
        malletX[0] = map.width() / 2;
        malletY[0] = map.height() - MALLET_RADIUS * 3;
        malletX[1] = map.width() / 2;
        malletY[1] = MALLET_RADIUS * 3;
        malletVx[0] = malletVy[0] = malletVx[1] = malletVy[1] = 0;
    }

    public void resetPuck() {
        placePuck(map.width() / 2, map.centerY());
    }

    /** 서브하는 플레이어 진영 한가운데(골대와 중앙선 사이)에 퍽을 멈춰 둔다. */
    public void placePuckForServe(int server) {
        placePuck(map.width() / 2, server == 0 ? map.height() * 3 / 4 : map.height() / 4);
    }

    private void placePuck(double x, double y) {
        puckX = x;
        puckY = y;
        puckVx = 0;
        puckVy = 0;
    }

    /** 위치·속도만 옮긴다. 맵은 그대로다(같은 맵끼리 쓴다). */
    public void copyFrom(GameState other) {
        puckX = other.puckX;
        puckY = other.puckY;
        puckVx = other.puckVx;
        puckVy = other.puckVy;
        for (int i = 0; i < 2; i++) {
            malletX[i] = other.malletX[i];
            malletY[i] = other.malletY[i];
            malletVx[i] = other.malletVx[i];
            malletVy[i] = other.malletVy[i];
        }
    }
}
