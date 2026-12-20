import { DayColumns } from '../../kit/charts/boardCharts';
import { STRIP_LEAD, type DayColumnData } from './view';

type Props = {
  days: DayColumnData[];
  selectedDayKey: string | null;
  onSelectDay: (dayKey: string) => void;
};

/** DeskActivity "Pick a day": one stacked column per day, each a button that filters the feed to that day. */
export default function ActivityChart({ days, selectedDayKey, onSelectDay }: Props) {
  return (
    <div className="ac-strip">
      <DayColumns flat days={days} label={STRIP_LEAD} selectedId={selectedDayKey} onPick={onSelectDay} />
    </div>
  );
}
