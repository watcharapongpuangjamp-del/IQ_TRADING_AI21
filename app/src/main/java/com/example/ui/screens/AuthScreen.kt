package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.model.IntegrationSettings
import com.example.model.PracticeConnectionMode
import com.example.model.PracticeSessionState
import com.example.ui.theme.LocalTradingColors

@Composable
fun AuthScreen(
    practiceSession: PracticeSessionState,
    integrationSettings: IntegrationSettings,
    isAuthBusy: Boolean,
    authError: String?,
    onClearAuthError: () -> Unit,
    onSignInPractice: (
        email: String,
        password: String,
        displayName: String,
        connectionMode: PracticeConnectionMode,
        backendBaseUrl: String,
        backendWsUrl: String,
        backendToken: String?,
        rememberSession: Boolean,
        otpCode: String
    ) -> Unit,
    onQuickEnterPracticeDemo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current

    var connectionMode by remember(practiceSession.connectionMode) {
        mutableStateOf(practiceSession.connectionMode)
    }
    var emailInput by remember(practiceSession.email) {
        mutableStateOf(practiceSession.email)
    }
    var passwordInput by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var otpInput by remember { mutableStateOf("") }
    var showOptionalOtp by remember { mutableStateOf(false) }
    var displayNameInput by remember(practiceSession.displayName) {
        mutableStateOf(
            practiceSession.displayName.takeIf { it != "Practice Trader" }.orEmpty()
        )
    }
    var backendUrlInput by remember(integrationSettings.backendBaseUrl) {
        mutableStateOf(integrationSettings.backendBaseUrl)
    }
    var backendWsUrlInput by remember(integrationSettings.backendWsUrl) {
        mutableStateOf(integrationSettings.backendWsUrl)
    }
    var backendTokenInput by remember { mutableStateOf("") }
    var rememberSession by remember(practiceSession.rememberSession) {
        mutableStateOf(practiceSession.rememberSession)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        tradingColors.surfaceCanvas,
                        tradingColors.surfaceElevated.copy(alpha = 0.72f),
                        tradingColors.surfaceCanvas
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 540.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Institutional Header & Practice Lock Banner
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = tradingColors.cyanContainer,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AccountCircle,
                                    contentDescription = "IQ Trading AI Practice Sign-In",
                                    tint = tradingColors.cyan,
                                    modifier = Modifier
                                        .padding(10.dp)
                                        .size(26.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "IQ TRADING AI",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Practice Account & ML Terminal",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tradingColors.cyan
                                )
                            }
                        }

                        Surface(
                            color = tradingColors.bullishContainer,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, tradingColors.bullish.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shield,
                                    contentDescription = null,
                                    tint = tradingColors.bullish,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "PRACTICE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tradingColors.bullish
                                )
                            }
                        }
                    }

                    Text(
                        text = "ลงชื่อเข้าใช้บัญชี Practice เพื่อทดสอบกลยุทธ์และเลือกโมเดล ML สำหรับการเทรดแบบ Manual และ Auto-Trade (ล็อกโหมด SIMULATION ปลอดภัย 100%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Connection Mode & Credential Sign-In Card
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, tradingColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "เลือกรูปแบบการเชื่อมต่อ Practice Account",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = connectionMode == PracticeConnectionMode.IQ_OPTION_DIRECT,
                            onClick = {
                                connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT
                                onClearAuthError()
                            },
                            label = {
                                Text(
                                    text = "IQ Option จริง (บัญชี Practice ตรงจากมือถือ)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.bullishContainer,
                                selectedLabelColor = tradingColors.bullish
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_mode_iq_direct")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = connectionMode == PracticeConnectionMode.STANDALONE_ON_DEVICE,
                                onClick = {
                                    connectionMode = PracticeConnectionMode.STANDALONE_ON_DEVICE
                                    onClearAuthError()
                                },
                                label = {
                                    Text(
                                        text = "Standalone Sim",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = tradingColors.cyanContainer,
                                    selectedLabelColor = tradingColors.cyan
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("auth_mode_standalone")
                            )
                            FilterChip(
                                selected = connectionMode == PracticeConnectionMode.HYBRID_BACKEND,
                                onClick = {
                                    connectionMode = PracticeConnectionMode.HYBRID_BACKEND
                                    onClearAuthError()
                                },
                                label = {
                                    Text(
                                        text = "Hybrid FastAPI",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = tradingColors.bullishContainer,
                                    selectedLabelColor = tradingColors.bullish
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("auth_mode_hybrid")
                            )
                        }
                    }

                    Text(
                        text = connectionMode.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (connectionMode == PracticeConnectionMode.STANDALONE_ON_DEVICE) {
                            tradingColors.cyan
                        } else {
                            tradingColors.bullish
                        }
                    )

                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = {
                            emailInput = it
                            if (authError != null) onClearAuthError()
                        },
                        label = { Text("อีเมลบัญชี Practice (เช่น trader@example.com)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_email_input")
                    )

                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = {
                            passwordInput = it
                            if (authError != null) onClearAuthError()
                        },
                        label = {
                            Text(
                                if (practiceSession.hasSavedCredentials) {
                                    "รหัสผ่านบัญชี Practice (เข้ารหัส Keystore AES-256)"
                                } else {
                                    "รหัสผ่านบัญชี Practice"
                                }
                            )
                        },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(
                                onClick = { passwordVisible = !passwordVisible },
                                modifier = Modifier.testTag("auth_toggle_password")
                            ) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (passwordVisible) "ซ่อนรหัสผ่าน" else "แสดงรหัสผ่าน"
                                )
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_password_input")
                    )

                    AnimatedVisibility(
                        visible = connectionMode != PracticeConnectionMode.STANDALONE_ON_DEVICE
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val needOtp = practiceSession.requiresTwoFactor || showOptionalOtp
                            if (!practiceSession.requiresTwoFactor) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showOptionalOtp = !showOptionalOtp },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = showOptionalOtp,
                                        onCheckedChange = { showOptionalOtp = it },
                                        modifier = Modifier.testTag("auth_toggle_otp_checkbox")
                                    )
                                    Text(
                                        text = "บัญชีเปิดใช้ 2FA / OTP (กรอกรหัสยืนยัน)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            AnimatedVisibility(visible = needOtp) {
                                OutlinedTextField(
                                    value = otpInput,
                                    onValueChange = {
                                        otpInput = it
                                        if (authError != null) onClearAuthError()
                                    },
                                    label = {
                                        val methodTag = practiceSession.twoFactorMethod.ifBlank { "SMS / App" }.uppercase()
                                        Text("รหัสยืนยัน 2FA / OTP ($methodTag)")
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_otp_input")
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = displayNameInput,
                        onValueChange = { displayNameInput = it },
                        label = { Text("ชื่อผู้ใช้งานที่แสดงใน Terminal (ไม่บังคับ)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_name_input")
                    )

                    AnimatedVisibility(visible = connectionMode == PracticeConnectionMode.HYBRID_BACKEND) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Router,
                                    contentDescription = null,
                                    tint = tradingColors.cyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "การตั้งค่า FastAPI Practice Gateway",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = tradingColors.cyan
                                )
                            }

                            OutlinedTextField(
                                value = backendUrlInput,
                                onValueChange = {
                                    backendUrlInput = it
                                    if (authError != null) onClearAuthError()
                                },
                                label = { Text("FastAPI REST URL (เช่น http://10.0.2.2:8000 หรือ https://...)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("auth_backend_url_input")
                            )

                            OutlinedTextField(
                                value = backendWsUrlInput,
                                onValueChange = { backendWsUrlInput = it },
                                label = { Text("WebSocket URL (ไม่บังคับ — อัตโนมัติจาก REST URL)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("auth_backend_ws_input")
                            )

                            OutlinedTextField(
                                value = backendTokenInput,
                                onValueChange = { backendTokenInput = it },
                                label = {
                                    Text(
                                        if (integrationSettings.hasBackendToken) {
                                            "Backend Bearer Token (เข้ารหัสไว้แล้ว)"
                                        } else {
                                            "Backend Bearer Token (ไม่บังคับ)"
                                        }
                                    )
                                },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("auth_backend_token_input")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { rememberSession = !rememberSession }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = rememberSession,
                            onCheckedChange = { rememberSession = it },
                            modifier = Modifier.testTag("auth_remember_checkbox")
                        )
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = tradingColors.cyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "จดจำเซสชัน & เข้ารหัสข้อมูลด้วย Android Keystore AES-256",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (!authError.isNullOrBlank()) {
                        Surface(
                            color = tradingColors.bearishContainer,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, tradingColors.bearish.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_error_banner")
                        ) {
                            Text(
                                text = authError,
                                style = MaterialTheme.typography.bodySmall,
                                color = tradingColors.bearish,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    Button(
                        onClick = {
                            onSignInPractice(
                                emailInput,
                                passwordInput,
                                displayNameInput,
                                connectionMode,
                                backendUrlInput,
                                backendWsUrlInput,
                                backendTokenInput.takeIf { it.isNotBlank() },
                                rememberSession,
                                otpInput
                            )
                        },
                        enabled = !isAuthBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tradingColors.bullish,
                            contentColor = tradingColors.surfaceCanvas
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("auth_signin_button")
                    ) {
                        if (isAuthBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = tradingColors.surfaceCanvas,
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("กำลังเชื่อมต่อ Practice Account...", fontWeight = FontWeight.Bold)
                        } else {
                            val btnLabel = when {
                                practiceSession.requiresTwoFactor -> "ยืนยันรหัส 2FA และเข้าสู่ Practice"
                                connectionMode == PracticeConnectionMode.IQ_OPTION_DIRECT -> "เชื่อมต่อ IQ Option Practice จริง"
                                connectionMode == PracticeConnectionMode.HYBRID_BACKEND -> "เชื่อมต่อ Hybrid Practice Account"
                                else -> "เข้าสู่ Standalone Practice Account"
                            }
                            Text(
                                text = btnLabel,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onQuickEnterPracticeDemo,
                        enabled = !isAuthBusy,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("auth_quick_demo_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = tradingColors.cyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Quick Practice Demo (ทดสอบทันทีบนเครื่อง)",
                            color = tradingColors.cyan,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
