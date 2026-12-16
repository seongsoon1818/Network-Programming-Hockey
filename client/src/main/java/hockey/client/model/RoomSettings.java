package hockey.client.model;

import hockey.common.physics.GameMap;

import java.util.List;

/** 방장이 정하는 방 설정. */
public record RoomSettings(int targetScore, boolean isPublic, GameMap map) {
    public static final List<Integer> TARGET_SCORES = List.of(3, 5, 7, 10);
    public static final RoomSettings DEFAULT = new RoomSettings(5, true, GameMap.CLASSIC);

    public RoomSettings {
        if (map == null) {
            throw new IllegalArgumentException("맵이 없습니다");
        }
    }
}
