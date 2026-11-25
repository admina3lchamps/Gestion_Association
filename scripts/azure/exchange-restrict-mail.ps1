# Limite l'envoi de mails de l'application à sa seule boîte expéditrice (ORG_MAIL_SENDER).
#
# Pourquoi : la permission Microsoft Graph « Mail.Send » (application) accordée par entra-app.sh autorise, par défaut,
# l'envoi au nom de N'IMPORTE QUELLE boîte du tenant. Si la clé du certificat de l'application fuitait, un attaquant
# pourrait envoyer des mails au nom du bureau ou de n'importe quel membre. Cette stratégie Exchange l'en empêche.
#
# Prérequis : PowerShell 7 (pwsh) et le module ExchangeOnlineManagement
#   Install-Module ExchangeOnlineManagement -Scope CurrentUser
# Pas de version bash : ces stratégies ne se règlent que par les commandes Exchange Online (ni az, ni Microsoft Graph).
# PowerShell 7 existe sous Linux et macOS : paquet de la distribution (Arch : « yay -S powershell-bin »), ou
#   dotnet tool install --global PowerShell     (pwsh est alors dans ~/.dotnet/tools)
# Usage (administrateur Exchange ou administrateur général du tenant) :
#   pwsh ./scripts/azure/exchange-restrict-mail.ps1 -AppId <ORG_ENTRA_CLIENT_ID> -Mailbox <ORG_MAIL_SENDER> [-Device]
# -Device : connexion par code à saisir sur https://microsoft.com/devicelogin, si aucun navigateur ne s'ouvre.
# À lancer une fois, après entra-app.sh. Relançable sans risque : une stratégie déjà présente est conservée.
param(
    [Parameter(Mandatory = $true)][string]$AppId,
    [Parameter(Mandatory = $true)][string]$Mailbox,
    [switch]$Device
)
$ErrorActionPreference = "Stop"

Import-Module ExchangeOnlineManagement
Connect-ExchangeOnline -ShowBanner:$false -Device:$Device

# Sans aucune stratégie dans le tenant, Exchange répond par une erreur (« object … couldn't be found ») et non par une
# liste vide : elle signifie « aucune stratégie ». Une autre cause (droits insuffisants) fera échouer la création ci-dessous.
$existing = $null
try {
    $existing = Get-ApplicationAccessPolicy | Where-Object { $_.AppId -eq $AppId }
} catch {
    Write-Host "Aucune stratégie existante trouvée (réponse d'Exchange : $($_.Exception.Message))"
}
if ($existing) {
    Write-Host "Stratégie déjà présente pour l'application $AppId : $($existing.ScopeName) ($($existing.AccessRight))"
} else {
    New-ApplicationAccessPolicy -AppId $AppId -PolicyScopeGroupId $Mailbox -AccessRight RestrictAccess `
        -Description "Gestion Association : envoi des mails uniquement depuis $Mailbox"
    Write-Host "Stratégie créée : l'application $AppId ne peut envoyer que depuis $Mailbox"
}

# Vérification (la prise en compte peut demander jusqu'à une heure)
Test-ApplicationAccessPolicy -AppId $AppId -Identity $Mailbox | Format-List AppId, Mailbox, AccessCheckResult
Write-Host "Une autre boîte doit indiquer « Denied » :"
$other = (Get-Mailbox -ResultSize 2 | Where-Object { $_.PrimarySmtpAddress -ne $Mailbox } | Select-Object -First 1)
if ($other) {
    Test-ApplicationAccessPolicy -AppId $AppId -Identity $other.PrimarySmtpAddress | Format-List AppId, Mailbox, AccessCheckResult
}
Disconnect-ExchangeOnline -Confirm:$false
