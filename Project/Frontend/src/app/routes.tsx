// Route table. Keep portal paths in step with app/navigation.ts.
import { Navigate, type RouteObject } from 'react-router';
import { AppLayout } from './AppLayout';
import { AccountLayout, RequireSession } from '../features/account';
import { RegisterPage } from '../pages/RegisterPage';
import { ActivationPage } from '../pages/ActivationPage';
import { SignInPage } from '../pages/SignInPage';
import { GoogleSignInPage } from '../pages/GoogleSignInPage';
import { BookingsPage } from '../pages/BookingsPage';
import { BookingDetailPage } from '../pages/BookingDetailPage';
import { GuestViewPage } from '../pages/GuestViewPage';
import { GuestRoomPage } from '../pages/GuestRoomPage';
import { RoomsPage } from '../pages/RoomsPage';
import { RoomEditPage } from '../pages/RoomEditPage';
import { ArchivedRoomPage } from '../pages/ArchivedRoomPage';
import { RoomNewPage } from '../pages/RoomNewPage';
import { PropertyNewPage } from '../pages/PropertyNewPage';
import { SearchPage } from '../pages/SearchPage';
import { AllReviewsRoute, ReviewsPage } from '../pages/ReviewsPage';
import { PromotionsPage } from '../pages/PromotionsPage';
import { EventsPage } from '../pages/EventsPage';
import { ProfilePage } from '../pages/ProfilePage';
import { PasswordSignInPage } from '../pages/PasswordSignInPage';
import { MorePage } from '../pages/MorePage';
import { NotFoundPage } from '../pages/NotFoundPage';

export const routes: RouteObject[] = [
  {
    element: <AccountLayout />,
    children: [
      { path: 'register', element: <RegisterPage /> },
      { path: 'activate', element: <ActivationPage /> },
      { path: 'sign-in', element: <SignInPage /> },
      // Account Service sends the browser here after Google.
      { path: 'sign-in/google', element: <GoogleSignInPage /> },
    ],
  },
  {
    element: <RequireSession />,
    children: [
      {
        element: <AppLayout />,
        children: [
          { index: true, element: <Navigate to="/bookings" replace /> },
          { path: 'bookings', element: <BookingsPage /> },
          { path: 'bookings/:bookingId', element: <BookingDetailPage /> },
          { path: 'guest-view', element: <GuestViewPage /> },
          { path: 'guest-view/rooms/:roomId', element: <GuestRoomPage /> },
          { path: 'rooms', element: <RoomsPage /> },
          { path: 'rooms/new', element: <RoomNewPage /> },
          { path: 'rooms/properties/new', element: <PropertyNewPage /> },
          { path: 'rooms/:roomId/edit', element: <RoomEditPage /> },
          { path: 'rooms/archived/:roomId', element: <ArchivedRoomPage /> },
          { path: 'search', element: <SearchPage /> },
          { path: 'reviews', element: <ReviewsPage /> },
          { path: 'reviews/all', element: <AllReviewsRoute /> },
          { path: 'promotions', element: <PromotionsPage /> },
          { path: 'events', element: <EventsPage /> },
          { path: 'profile', element: <ProfilePage /> },
          { path: 'profile/password', element: <PasswordSignInPage /> },
          { path: 'more', element: <MorePage /> },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
    ],
  },
];
