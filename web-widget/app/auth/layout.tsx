import React from 'react';
import AuthRouteTransition from './_components/auth-route-transition';

export default function AuthLayout({ children }: { children: React.ReactNode }) {
  return <AuthRouteTransition>{children}</AuthRouteTransition>;
}
