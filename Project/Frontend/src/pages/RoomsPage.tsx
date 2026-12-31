import { CategoryReminder } from '../features/profile';
import { RoomsOverviewPage } from '../features/rooms';

export function RoomsPage() {
  return <RoomsOverviewPage notice={<CategoryReminder />} />;
}
