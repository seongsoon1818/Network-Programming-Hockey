package hockey.client.game;

import static hockey.common.physics.PhysicsConstants.TICK_RATE;

/**
 * 온라인 경기의 지연과 보정 크기를 잰다. 서로 다른 컴퓨터로 시험할 때 화면에 띄우고, 경기가 끝나면 요약을 남긴다.
 *
 * 지연은 따로 핑 메시지를 두지 않고 상태 메시지의 "처리한 입력 번호"로 잰다. 상태가 왔을 때 내가 이미 보낸 입력 중
 * 서버가 아직 반영하지 않은 개수가 곧 "입력을 보내고 그 결과를 받기까지" 걸린 틱 수다. 한 번 잰 값은 틱 단위(17ms)라
 * 거칠지만, 서버와 클라이언트의 틱 시점이 조금씩 어긋나므로 여러 번의 평균은 그보다 촘촘해진다.
 * 같은 컴퓨터에서는 0ms(가끔 17ms)로 나온다.
 *
 * 보정 크기는 서버 상태를 받은 순간 화면의 퍽이 있어야 할 자리에서 얼마나 벗어나 있었는지(px)다.
 * 골 뒤 리셋처럼 바로 맞추는 큰 차이는 오차가 아니므로 빼고 센다.
 *
 * 모든 메서드는 EDT에서 부른다.
 */
public final class NetStats {
    /** 화면 값의 지수 이동 평균 비율. 60Hz 상태 기준으로 약 0.5초에 걸쳐 따라간다. */
    private static final double SMOOTHING = 0.05;

    private double shownDelayTicks = -1;
    private double shownCorrection = -1;
    private long delaySamples;
    private long delayTickSum;
    private long delayTicksMax;
    private long correctionSamples;
    private double correctionSum;
    private double correctionMax;

    /**
     * 서버 상태 하나를 받았다.
     *
     * @param pendingInputs 이 상태가 아직 반영하지 않은 내 입력 개수. 첫 입력이 반영되기 전이면 음수로 넘기고, 세지 않는다.
     * @param correction    보정 크기(px). 바로 맞춘 큰 차이면 NaN으로 넘기고, 세지 않는다.
     */
    public void record(long pendingInputs, double correction) {
        if (pendingInputs >= 0) {
            delaySamples++;
            delayTickSum += pendingInputs;
            delayTicksMax = Math.max(delayTicksMax, pendingInputs);
            shownDelayTicks = shownDelayTicks < 0 ? pendingInputs
                    : shownDelayTicks + (pendingInputs - shownDelayTicks) * SMOOTHING;
        }
        if (!Double.isNaN(correction)) {
            correctionSamples++;
            correctionSum += correction;
            correctionMax = Math.max(correctionMax, correction);
            shownCorrection = shownCorrection < 0 ? correction
                    : shownCorrection + (correction - shownCorrection) * SMOOTHING;
        }
    }

    /** 화면에 띄울 지연(ms, 평활). 아직 모르면 -1. */
    public long delayMs() {
        return shownDelayTicks < 0 ? -1 : Math.round(ticksToMs(shownDelayTicks));
    }

    /** 화면에 띄울 보정 크기(px, 평활). 아직 모르면 -1. */
    public double correctionPx() {
        return shownCorrection;
    }

    /** 게임 화면 위쪽에 띄울 한 줄. 아직 상태를 받지 못했으면 null. */
    public String line() {
        long delay = delayMs();
        if (delay < 0) {
            return null;
        }
        return String.format("지연 %dms · 보정 %.1fpx", delay, Math.max(shownCorrection, 0));
    }

    /** 경기 전체 요약(평균·최대). 상태를 받지 못했으면 null. */
    public String summary() {
        if (delaySamples == 0) {
            return null;
        }
        return String.format("지연 평균 %.0fms 최대 %.0fms (상태 %d개) · 보정 평균 %.1fpx 최대 %.1fpx",
                ticksToMs((double) delayTickSum / delaySamples), ticksToMs(delayTicksMax), delaySamples,
                correctionSamples == 0 ? 0 : correctionSum / correctionSamples, correctionMax);
    }

    private static double ticksToMs(double ticks) {
        return ticks * 1000.0 / TICK_RATE;
    }
}
