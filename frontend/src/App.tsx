import { Navigate, Route, Routes } from 'react-router-dom';
import AppShell from './components/AppShell';
import RequireRole from './auth/RequireRole';
import { roleHome, useAuth } from './auth/AuthContext';
import AckPage from './pages/AckPage';
import ChangePasswordPage from './pages/ChangePasswordPage';
import ForgotPasswordPage from './pages/ForgotPasswordPage';
import LoginPage from './pages/LoginPage';
import SetPasswordPage from './pages/SetPasswordPage';
import AuditLogPage from './pages/admin/AuditLogPage';
import AdminDashboardPage from './pages/admin/dashboard/AdminDashboardPage';
import EmailLogPage from './pages/admin/EmailLogPage';
import ReportsPage from './pages/admin/reports/ReportsPage';
import RoomsPage from './pages/admin/RoomsPage';
import SettingsPage from './pages/admin/SettingsPage';
import SystemHealthPage from './pages/admin/health/SystemHealthPage';
import PrivacyPage from './pages/admin/privacy/PrivacyPage';
import UsersPage from './pages/admin/UsersPage';
import CheckInPage from './pages/guard/CheckInPage';
import GuardDashboardPage from './pages/guard/GuardDashboardPage';
import InterviewerDashboardPage from './pages/interviewer/InterviewerDashboardPage';

function Home() {
  const { user } = useAuth();
  if (user === undefined) return null;
  return <Navigate to={user ? roleHome(user.role) : '/login'} replace />;
}

export default function App() {
  return (
    <Routes>
      {/* public */}
      <Route path="/login" element={<LoginPage />} />
      <Route path="/forgot-password" element={<ForgotPasswordPage />} />
      <Route path="/set-password/:token" element={<SetPasswordPage />} />
      <Route path="/ack/:token" element={<AckPage />} />
      <Route path="/change-password" element={<ChangePasswordPage />} />

      {/* authenticated, one live stream per tab */}
      <Route element={<RequireRole roles={['GUARD']} />}>
        <Route element={<AppShell />}>
          <Route path="/guard" element={<GuardDashboardPage />} />
          <Route path="/guard/check-in" element={<CheckInPage />} />
        </Route>
      </Route>
      <Route element={<RequireRole roles={['INTERVIEWER']} />}>
        <Route element={<AppShell />}>
          <Route path="/interviewer" element={<InterviewerDashboardPage />} />
        </Route>
      </Route>
      <Route element={<RequireRole roles={['ADMIN']} />}>
        <Route element={<AppShell />}>
          <Route path="/admin" element={<AdminDashboardPage />} />
          <Route path="/admin/users" element={<UsersPage />} />
          <Route path="/admin/reports" element={<ReportsPage />} />
          <Route path="/admin/rooms" element={<RoomsPage />} />
          <Route path="/admin/settings" element={<SettingsPage />} />
          <Route path="/admin/emails" element={<EmailLogPage />} />
          <Route path="/admin/audit" element={<AuditLogPage />} />
          <Route path="/admin/privacy" element={<PrivacyPage />} />
          <Route path="/admin/health" element={<SystemHealthPage />} />
        </Route>
      </Route>
      <Route path="*" element={<Home />} />
    </Routes>
  );
}
