package hockey.client.model;

import hockey.common.physics.GameMap;

/** 맵의 화면 이름과 짧은 설명. 메시지에는 enum 이름(CLASSIC 등)이 오고, 화면에는 이 이름을 띄운다. */
public final class MapNames {
    private MapNames() {}

    public static String label(GameMap map) {
        return switch (map) {
            case CLASSIC -> "기본";
            case BUMPER -> "범퍼";
            case FORTRESS -> "요새";
        };
    }

    /** 메시지로 받은 이름. 모르는 이름이면 받은 그대로 보여 준다(방 목록). */
    public static String label(String wire) {
        GameMap map = GameMap.fromWire(wire);
        return map == null ? wire : label(map);
    }

    public static String description(GameMap map) {
        return switch (map) {
            case CLASSIC -> "장애물 없는 기본 경기장";
            case BUMPER -> "더 큰 경기장 · 범퍼가 퍽을 세게 튕겨 냅니다";
            case FORTRESS -> "더 큰 경기장 · 골대 앞 벽을 피해 꺾어 넣어야 합니다";
        };
    }
}
