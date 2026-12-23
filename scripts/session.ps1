# Share one authenticated session with all requests in a verification script.
function Connect-DataxApi([string]$Api) {
    $base = $Api.TrimEnd('/')
    $uri = [uri]$base
    if (-not $uri.IsAbsoluteUri -or ($uri.Scheme -ne 'https' -and ($uri.Scheme -ne 'http' -or -not $uri.IsLoopback))) {
        throw 'Use a local HTTP endpoint or HTTPS for API login.'
    }
    $options = @{
        WebSession = New-Object Microsoft.PowerShell.Commands.WebRequestSession
        TimeoutSec = 20
        MaximumRedirection = 0
    }
    $login = @{
        username = if ($env:DATAX_ADMIN_USER) { $env:DATAX_ADMIN_USER } else { 'admin' }
        password = if ($env:DATAX_ADMIN_PASSWORD) { $env:DATAX_ADMIN_PASSWORD } else { 'admin' }
    }
    $current = Invoke-RestMethod @options -Uri "$base/auth/current"
    $headers = @{ 'X-CSRF-TOKEN' = $current.data.csrfToken }
    $null = Invoke-RestMethod @options -Uri "$base/auth/login" -Method Post -Headers $headers -Body $login
    $current = Invoke-RestMethod @options -Uri "$base/auth/current"
    if (-not $current.data.username -or -not $current.data.csrfToken) { throw 'DataX API login failed.' }
    return @{ WebSession = $options.WebSession; Headers = @{ 'X-CSRF-TOKEN' = $current.data.csrfToken } }
}
