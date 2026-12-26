import { useEffect, useRef, useState } from "react";
import UPlot from "uplot";
import "uplot/dist/uPlot.min.css";

interface UsageChartProps {
  title: string;
  /** Seconds, and one value for each. Null where nothing was measured, which leaves a gap. */
  at: number[];
  values: (number | null)[];
  token: "--color-accent-mead" | "--color-info-frost";
  /** The scale always reaches at least this high, so small changes do not look like big ones. */
  top: number;
  format: (value: number) => string;
  off: string | null;
  note?: string | undefined;
}

const HOUR = 3600;
const token = (name: string) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

export function UsageChart({ title, at, values, token: color, top, format, off, note }: UsageChartProps) {
  const box = useRef<HTMLDivElement>(null);
  const plot = useRef<UPlot | null>(null);
  const [tip, setTip] = useState<{ left: number; text: string } | null>(null);
  const current = values.at(-1) ?? null;
  const known = values.some((value) => value !== null);

  // The chart is made once and then only gets new data.
  const data = useRef<UPlot.AlignedData>([[], []]);
  useEffect(() => {
    data.current = [at, values];
    plot.current?.setData(data.current);
  }, [at, values]);

  useEffect(() => {
    const element = box.current;
    if (!element || !known) return;
    const text = token("--color-text-muted");
    const line = token("--color-line");
    const axis = { stroke: text, font: `14px ${token("--font-body")}`, ticks: { show: false } };
    const chart = new UPlot(
      {
        width: element.clientWidth,
        height: 170,
        legend: { show: false },
        cursor: { y: false, drag: { x: false, y: false }, points: { size: 9 } },
        scales: {
          x: { range: () => { const now = data.current[0].at(-1) ?? 0; return [now - HOUR, now]; } },
          y: { range: (_, __, max) => [0, max > top ? max * 1.1 : top] },
        },
        series: [{}, { stroke: token(color), fill: `${token(color)}22`, width: 2, points: { show: false } }],
        axes: [
          { ...axis, grid: { show: false }, size: 30, space: 90, values: (_, ticks) => ticks.map((tick) => new Date(tick * 1000).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" })) },
          { ...axis, grid: { stroke: line, width: 1 }, size: 64, space: 50, values: (_, ticks) => ticks.map(format) },
        ],
        hooks: {
          setCursor: [
            ({ cursor, data: shown, valToPos, bbox }) => {
              const index = cursor.idx;
              const value = index == null ? null : shown[1]?.[index];
              const time = index == null ? null : shown[0][index];
              if (value == null || time == null) return setTip(null);
              const left = valToPos(time, "x") + bbox.left / devicePixelRatio;
              setTip({ left, text: `${format(value)} at ${new Date(time * 1000).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" })}` });
            },
          ],
        },
      },
      data.current,
      element,
    );
    plot.current = chart;
    const resized = new ResizeObserver(() => chart.setSize({ width: element.clientWidth, height: 170 }));
    resized.observe(element);
    return () => {
      resized.disconnect();
      chart.destroy();
      plot.current = null;
    };
  }, [known, color, top, format]);

  return (
    <section className="panel">
      <div className="chart-head">
        <h2>{title}</h2>
        {current !== null && <span className="chart-now">{format(current)}</span>}
      </div>
      {known ? (
        <div className="chart" ref={box}>
          {tip && <span className="chart-tip" style={tip.left > 220 ? { left: tip.left - 12, transform: "translateX(-100%)" } : { left: tip.left + 12 }}>{tip.text}</span>}
        </div>
      ) : (
        <div className="chart-off">{off ?? "Collecting the first readings"}</div>
      )}
      {note && <p className="hint">{note}</p>}
    </section>
  );
}
