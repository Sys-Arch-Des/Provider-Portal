import { ProfileApiProvider, PropertyProfilePage, createMockProfileApi } from './modules/profile';
import { PortalHeader } from './shared/ui/PortalHeader';

const profileApi = createMockProfileApi();
window.profileApi = profileApi; // lets you trigger error cases from the browser console

export default function App() {
  return (
    <ProfileApiProvider api={profileApi}>
      <PortalHeader active="Profile" propertyName="Lotus Riverside Hotel" />
      <PropertyProfilePage />
    </ProfileApiProvider>
  );
}