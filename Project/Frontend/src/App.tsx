import { ProfileApiProvider, PropertyProfilePage, createMockProfileApi, type MockProfileApi } from './features/profile';
import { PortalHeader } from './components/common/PortalHeader';

declare global {
  interface Window {
    /** Mock API, exposed so error cases can be triggered from the browser console. */
    profileApi?: MockProfileApi;
  }
}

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
