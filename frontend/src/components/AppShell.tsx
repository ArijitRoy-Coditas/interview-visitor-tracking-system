import { useState, type ReactNode } from 'react';
import { NavLink, Outlet, useNavigate } from 'react-router-dom';
import { AppBar, Box, Button, Container, IconButton, Menu, MenuItem, Toolbar, Typography } from '@mui/material';
import AccountCircleIcon from '@mui/icons-material/AccountCircle';
import { roleHome, useAuth } from '../auth/AuthContext';
import { LiveProvider, useLiveState } from '../live/LiveContext';
import type { Role } from '../types';
import LiveIndicator from './LiveIndicator';

interface NavItem { to: string; label: string }

export const NAV: Record<Role, NavItem[]> = {
  GUARD: [{ to: '/guard', label: 'Inside now' }, { to: '/guard/check-in', label: 'New check-in' }],
  INTERVIEWER: [{ to: '/interviewer', label: 'My candidates' }],
  ADMIN: [
    { to: '/admin', label: 'Dashboard' },
    { to: '/admin/reports', label: 'Reports' },
    { to: '/admin/users', label: 'Users' },
    { to: '/admin/rooms', label: 'Rooms' },
    { to: '/admin/settings', label: 'Settings' },
    { to: '/admin/emails', label: 'Email log' },
    { to: '/admin/audit', label: 'Audit log' },
    { to: '/admin/privacy', label: 'Privacy' },
    { to: '/admin/health', label: 'System health' },
  ],
};

function Bar() {
  const { user, logout } = useAuth();
  const live = useLiveState();
  const nav = useNavigate();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  if (!user) return null;
  return (
    <AppBar position="sticky" color="primary" enableColorOnDark>
      <Toolbar sx={{ gap: 1, flexWrap: 'wrap' }}>
        <Typography variant="h6" component="span" sx={{ mr: 2, cursor: 'pointer' }} onClick={() => nav(roleHome(user.role))}>Visitor Tracker</Typography>
        <Box component="nav" aria-label="Main" sx={{ display: 'flex', gap: 0.5, flexWrap: 'wrap', flexGrow: 1 }}>
          {NAV[user.role].map((n) => (
            <Button key={n.to} color="inherit" component={NavLink} to={n.to} end
              sx={{ minHeight: 44, '&.active': { textDecoration: 'underline', textUnderlineOffset: 6, fontWeight: 700 } }}>{n.label}</Button>
          ))}
        </Box>
        <LiveIndicator state={live} />
        <IconButton color="inherit" aria-label={`Account menu for ${user.name}`} onClick={(e) => setAnchor(e.currentTarget)} sx={{ width: 48, height: 48 }}><AccountCircleIcon /></IconButton>
        <Menu anchorEl={anchor} open={!!anchor} onClose={() => setAnchor(null)}>
          <MenuItem disabled>{user.name} ({user.role.toLowerCase()})</MenuItem>
          <MenuItem onClick={() => { setAnchor(null); nav('/change-password'); }}>Change password</MenuItem>
          <MenuItem onClick={() => { setAnchor(null); void logout().then(() => nav('/login', { replace: true })); }}>Log out</MenuItem>
        </Menu>
      </Toolbar>
    </AppBar>
  );
}

/** The authenticated frame: top bar, role navigation, one live stream for the whole tab. */
export default function AppShell({ children }: { children?: ReactNode }) {
  return (
    <LiveProvider>
      <Bar />
      <Container maxWidth="xl" component="main" sx={{ py: 3 }}>{children ?? <Outlet />}</Container>
    </LiveProvider>
  );
}
