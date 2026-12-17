// App-wide providers. Feature APIs are chosen here, from config/env.
import type { ReactNode } from 'react';
import {
  ProfileApiProvider,
  createHttpProfileApi,
  createMockProfileApi,
  type MockProfileApi,
  type ProfileApi,
} from '../features/profile';
import { BookingServiceProvider, createHttpBookingService, createMockBookingService } from '../features/bookings';
import { RoomServiceProvider, createHttpRoomService, createMockRoomService } from '../features/rooms';
import { DiscountServiceProvider, createHttpDiscountService, createMockDiscountService } from '../features/promotions';
import { HttpClient } from '../services/http/httpClient';
import { ToastProvider } from '../components/common/Toast';
import { env } from '../config/env';

declare global {
  interface Window {
    /** Mock API, exposed so error cases can be triggered from the browser console. */
    profileApi?: MockProfileApi;
  }
}

function createProfileApi(): ProfileApi {
  if (!env.useMockApi) return createHttpProfileApi(new HttpClient({ baseUrl: env.apiBaseUrl }));
  const mock = createMockProfileApi();
  window.profileApi = mock; // lets you trigger error cases from the browser console
  return mock;
}

const profileApi = createProfileApi();
const roomService = env.useMockApi
  ? createMockRoomService()
  : createHttpRoomService(new HttpClient({ baseUrl: env.apiBaseUrl }));

const bookingService = env.useMockApi
  ? createMockBookingService()
  : createHttpBookingService(new HttpClient({ baseUrl: env.apiBaseUrl }));

// Discounts need the signed-in session. When the shared client with the session store (#113) is merged, pass that
// client here instead of a new HttpClient, like the other services.
const discountService = env.useMockApi
  ? createMockDiscountService()
  : createHttpDiscountService(new HttpClient({ baseUrl: env.apiBaseUrl }));

export function AppProviders({ children }: { children: ReactNode }) {
  return (
    <ProfileApiProvider api={profileApi}>
      <RoomServiceProvider service={roomService}>
        <BookingServiceProvider service={bookingService}>
          <DiscountServiceProvider service={discountService}>
            <ToastProvider>{children}</ToastProvider>
          </DiscountServiceProvider>
        </BookingServiceProvider>
      </RoomServiceProvider>
    </ProfileApiProvider>
  );
}
