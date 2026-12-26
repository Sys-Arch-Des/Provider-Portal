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
import { AccountServiceProvider, createHttpAccountService, createMockAccountService } from '../features/account';
import { RatingServiceProvider, createHttpRatingService, createMockRatingService } from '../features/reviews';
import { SearchServiceProvider, createHttpSearchService, createMockSearchService } from '../features/search';
import { HttpClient } from '../services/http/httpClient';
import { sessionStore } from '../services/http/sessionStore';
import { ToastProvider } from '../components/common/Toast';
import { env } from '../config/env';

declare global {
  interface Window {
    /** Mock API, exposed so error cases can be triggered from the browser console. */
    profileApi?: MockProfileApi;
  }
}

const httpClient = new HttpClient({ baseUrl: env.apiBaseUrl, sessionStore });

function createProfileApi(): ProfileApi {
  if (!env.useMockApi) return createHttpProfileApi(httpClient);
  const mock = createMockProfileApi();
  window.profileApi = mock; // lets you trigger error cases from the browser console
  return mock;
}

const profileApi = createProfileApi();
const roomService = env.useMockApi
  ? createMockRoomService()
  : createHttpRoomService(httpClient);

const bookingService = env.useMockApi
  ? createMockBookingService()
  : createHttpBookingService(httpClient);

const discountService = env.useMockApi
  ? createMockDiscountService()
  : createHttpDiscountService(httpClient);

const accountService = env.useMockApi
  ? createMockAccountService()
  : createHttpAccountService(httpClient);

const ratingService = env.useMockApi
  ? createMockRatingService()
  : createHttpRatingService(httpClient);

const searchService = env.useMockApi
  ? createMockSearchService()
  : createHttpSearchService(httpClient);

export function AppProviders({ children }: { children: ReactNode }) {
  return (
    <ProfileApiProvider api={profileApi}>
      <RoomServiceProvider service={roomService}>
        <BookingServiceProvider service={bookingService}>
          <DiscountServiceProvider service={discountService}>
            <RatingServiceProvider service={ratingService}>
              <AccountServiceProvider service={accountService}>
                <SearchServiceProvider service={searchService}>
                  <ToastProvider>{children}</ToastProvider>
                </SearchServiceProvider>
              </AccountServiceProvider>
            </RatingServiceProvider>
          </DiscountServiceProvider>
        </BookingServiceProvider>
      </RoomServiceProvider>
    </ProfileApiProvider>
  );
}
