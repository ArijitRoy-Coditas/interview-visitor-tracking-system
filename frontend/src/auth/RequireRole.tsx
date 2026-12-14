import { Box, CircularProgress } from '@mui/material';
import { Navigate, Outlet, useLocation } from 'react-router-dom';
import type { Role } from '../types';
import { roleHome, useAuth } from './AuthContext';

/** Route guard: login required, forced password change, and the role must match (UI only; the API enforces it too). */
export default function RequireRole({ roles }: { roles: Role[] }) {
  const { user } = useAuth();
  const loc = useLocation();
  if (user === undefined) return <Box textAlign="center" py={8}><CircularProgress aria-label="Loading" /></Box>;
  if (user === null) return <Navigate to={`/login?next=${encodeURIComponent(loc.pathname + loc.search)}`} replace />;
  if (user.mustChangePassword) return <Navigate to="/change-password" replace />;
  if (!roles.includes(user.role)) return <Navigate to={roleHome(user.role)} replace />;
  return <Outlet />;
}
