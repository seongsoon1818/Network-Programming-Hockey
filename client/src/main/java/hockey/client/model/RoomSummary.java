package hockey.client.model;

/** 방 목록의 한 줄. map은 메시지로 받은 맵 이름 그대로다({@link MapNames#label(String)}로 보여 준다). */
public record RoomSummary(String code, String hostName, int targetScore, String map, int playerCount) {
    public static final int CAPACITY = 2;

    public boolean isFull() {
        return playerCount >= CAPACITY;
    }
}
