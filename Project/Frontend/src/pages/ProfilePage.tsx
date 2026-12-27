import { SignOutButton } from '../features/account';
import { PropertyProfilePage } from '../features/profile';

export function ProfilePage() {
  return <PropertyProfilePage signOut={<SignOutButton />} />;
}
