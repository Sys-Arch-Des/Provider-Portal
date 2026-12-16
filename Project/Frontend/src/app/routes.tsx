// Route table. Every page renders inside AppLayout. Keep paths in step with app/navigation.ts.
import { Navigate, type RouteObject } from 'react-router';
import { AppLayout } from './AppLayout';
import { BookingsPage } from '../pages/BookingsPage';
import { GuestViewPage } from '../pages/GuestViewPage';
import { RoomsPage } from '../pages/RoomsPage';
import { SearchPage } from '../pages/SearchPage';
import { ReviewsPage } from '../pages/ReviewsPage';
import { PromotionsPage } from '../pages/PromotionsPage';
import { EventsPage } from '../pages/EventsPage';
import { ProfilePage } from '../pages/ProfilePage';
import { MorePage } from '../pages/MorePage';
import { NotFoundPage } from '../pages/NotFoundPage';

export const routes: RouteObject[] = [
  {
    element: <AppLayout />,
    children: [
      { index: true, element: <Navigate to="/bookings" replace /> },
      { path: 'bookings', element: <BookingsPage /> },
      { path: 'guest-view', element: <GuestViewPage /> },
      { path: 'rooms', element: <RoomsPage /> },
      { path: 'search', element: <SearchPage /> },
      { path: 'reviews', element: <ReviewsPage /> },
      { path: 'promotions', element: <PromotionsPage /> },
      { path: 'events', element: <EventsPage /> },
      { path: 'profile', element: <ProfilePage /> },
      { path: 'more', element: <MorePage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
];
