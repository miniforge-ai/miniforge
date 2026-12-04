# Preserve Kubernetes API TLS identity through a private tunnel

The provider pins the Kubernetes API URL at the start of each operation.
When the kubeconfig specifies a distinct TLS hostname, pin it from the same
context read and pass it alongside the URL. An SSM loopback endpoint can then
verify the original EKS API certificate. Contexts without a separate TLS name
keep the existing command line.

Verified with 25 Kubernetes provider tests and 145 assertions. The patched
provider reached the real private Sandbox EKS API over SSM and returned
`no-eligible-nodes` for the native Nitro profile. This exercises the private
transport without creating a namespace or qualifying the runtime.

[PLATFORM-4119](https://kiddom.atlassian.net/browse/PLATFORM-4119) · #2507
